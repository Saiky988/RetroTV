package com.saiky.retrotv.net

import com.saiky.retrotv.data.ConsoleSystem
import com.saiky.retrotv.data.GameRepository
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local Wi-Fi HTTP server so users can optionally upload extra ROMs
 * straight from a phone or PC browser on the same home network without USB drives.
 */
class WifiUploadServer(
    private val repository: GameRepository,
    private val port: Int = 8080,
    private val onRomUploaded: (fileName: String, system: ConsoleSystem) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun start(): String? {
        if (running.get()) return getServerUrl()
        return runCatching {
            val socket = ServerSocket(port).apply { reuseAddress = true }
            serverSocket = socket
            running.set(true)
            executor.execute { acceptLoop(socket) }
            getServerUrl()
        }.getOrNull()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor.shutdownNow()
    }

    fun getServerUrl(): String {
        val ip = findLocalIpv4() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val client = socket.accept()
                executor.execute { handleClient(client) }
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLineAscii(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.ROOT)
            val fullTarget = parts[1]
            val path = fullTarget.substringBefore('?')
            val query = if ('?' in fullTarget) fullTarget.substringAfter('?') else ""

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] =
                        line.substring(idx + 1).trim()
                }
            }

            if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", UPLOAD_PAGE_HTML.toByteArray(Charsets.UTF_8))
                }
                method == "PUT" && path == "/upload" -> {
                    handleUpload(input, output, query, headers)
                }
                else -> {
                    writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found".toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    private fun handleUpload(
        input: InputStream,
        output: OutputStream,
        query: String,
        headers: Map<String, String>,
    ) {
        val params = parseQuery(query)
        val rawName = params["name"]?.trim().orEmpty()
        val systemId = params["system"]?.trim().orEmpty()
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L

        if (rawName.isEmpty()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"Thiếu tên file"}""")
            return
        }
        if (contentLength <= 0L || contentLength > GameRepository.MAX_SINGLE_ROM_BYTES) {
            writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"Kích thước file phải từ 1B đến 64MB"}""")
            return
        }

        val ext = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val system = if (systemId.isNotEmpty() && systemId != "auto") {
            ConsoleSystem.fromId(systemId)
        } else {
            ConsoleSystem.detectFromExtension(ext)
        }
        if (system == null) {
            writeJson(
                output,
                400,
                "Bad Request",
                """{"ok":false,"error":"File .$ext cần chọn hệ máy thủ công (NES/SNES/Sega/GB/GBA)"}""",
            )
            return
        }

        val boundedStream = BoundedInputStream(input, contentLength)
        val result = runCatching {
            repository.saveUserRomStream(boundedStream, rawName, system)
        }
        result.onSuccess { saved ->
            onRomUploaded(saved.name, system)
            writeJson(
                output,
                200,
                "OK",
                """{"ok":true,"name":${jsonString(saved.name)},"system":${jsonString(system.shortLabel)}}""",
            )
        }.onFailure { err ->
            writeJson(
                output,
                400,
                "Bad Request",
                """{"ok":false,"error":${jsonString(err.message ?: "Lỗi lưu file")}}""",
            )
        }
    }

    private fun writeJson(output: OutputStream, code: Int, reason: String, body: String) {
        writeResponse(output, code, reason, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
    ) {
        val header = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun readLineAscii(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var gotAny = false
        while (true) {
            val b = input.read()
            if (b == -1) return if (gotAny) baos.toString("US-ASCII") else null
            gotAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 8192) return null
        }
        return baos.toString("US-ASCII")
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            key to value
        }.toMap()
    }

    private fun jsonString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "")
        return "\"$escaped\""
    }

    private fun findLocalIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val candidates = mutableListOf<String>()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            return ip
                        }
                        candidates += ip
                    }
                }
            }
            candidates.firstOrNull()
        }.getOrNull()
    }

    private class BoundedInputStream(
        input: InputStream,
        private var remaining: Long,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = super.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val maxRead = minOf(len.toLong(), remaining).toInt()
            val n = super.read(b, off, maxRead)
            if (n > 0) remaining -= n.toLong()
            return n
        }
    }

    companion object {
        private val UPLOAD_PAGE_HTML = """
            <!doctype html>
            <html lang="vi">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>RetroTV - Thêm ROM qua Wi-Fi</title>
              <style>
                * { box-sizing: border-box; font-family: system-ui, -apple-system, sans-serif; }
                body { margin: 0; padding: 24px; background: #0d1117; color: #f0f6fc; display: flex; justify-content: center; }
                .card { width: 100%; max-width: 520px; background: #161b22; border: 1px solid #30363d; border-radius: 16px; padding: 24px; }
                h1 { margin: 0 0 8px; font-size: 22px; color: #22d3ee; }
                p { margin: 0 0 18px; color: #9ca3af; font-size: 14px; line-height: 1.5; }
                label { display: block; font-size: 13px; color: #c9d1d9; margin: 12px 0 6px; }
                select, input[type=file] { width: 100%; padding: 12px; border-radius: 10px; border: 1px solid #30363d; background: #0d1117; color: #f0f6fc; }
                button { width: 100%; margin-top: 18px; padding: 14px; border: 0; border-radius: 10px; background: #22d3ee; color: #0b1120; font-size: 16px; font-weight: 700; cursor: pointer; }
                button:disabled { opacity: 0.5; }
                #log { margin-top: 16px; font-size: 14px; white-space: pre-line; color: #a7f3d0; }
                .err { color: #fca5a5 !important; }
              </style>
            </head>
            <body>
              <div class="card">
                <h1>RetroTV • Gửi ROM lên TV</h1>
                <p>Hỗ trợ: .nes, .sfc, .smc, .md, .bin, .gen, .sms, .gg, .gb, .gbc, .gba hoặc .zip (tối đa 64 MB/file). Chỉ dùng ROM hợp pháp bạn sở hữu.</p>
                <label for="system">Hệ máy</label>
                <select id="system">
                  <option value="auto">Tự nhận diện theo đuôi file</option>
                  <option value="nes">NES (4 nút)</option>
                  <option value="snes">SNES (Đĩa mềm)</option>
                  <option value="genesis">Sega Genesis</option>
                  <option value="gb">Game Boy</option>
                  <option value="gbc">Game Boy Color</option>
                  <option value="gba">Game Boy Advance</option>
                </select>
                <label for="files">Chọn một hoặc nhiều file game</label>
                <input id="files" type="file" multiple accept=".nes,.sfc,.smc,.md,.bin,.gen,.sms,.gg,.gb,.gbc,.gba,.zip" />
                <button id="send">Gửi lên Android TV</button>
                <div id="log"></div>
              </div>
              <script>
                const btn = document.getElementById('send');
                const log = document.getElementById('log');
                btn.onclick = async () => {
                  const files = Array.from(document.getElementById('files').files || []);
                  const sys = document.getElementById('system').value;
                  if (!files.length) { log.className = 'err'; log.textContent = 'Chưa chọn file nào.'; return; }
                  btn.disabled = true;
                  log.className = '';
                  const lines = [];
                  for (const f of files) {
                    log.textContent = 'Đang gửi: ' + f.name + '...';
                    try {
                      const url = '/upload?name=' + encodeURIComponent(f.name) + '&system=' + encodeURIComponent(sys);
                      const res = await fetch(url, { method: 'PUT', body: f });
                      const data = await res.json();
                      if (data.ok) lines.push('✓ ' + data.name + ' [' + data.system + ']');
                      else lines.push('✗ ' + f.name + ': ' + (data.error || 'Lỗi'));
                    } catch (e) {
                      lines.push('✗ ' + f.name + ': Mất kết nối');
                    }
                  }
                  log.textContent = lines.join('\n');
                  btn.disabled = false;
                };
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
