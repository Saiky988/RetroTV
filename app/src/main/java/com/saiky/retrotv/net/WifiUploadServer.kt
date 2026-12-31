package com.saiky.retrotv.net

import android.content.Context
import android.os.Build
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
 * Local Wi-Fi Transfer Portal HTTP server for RetroTV.
 * Serves assets/web/upload.html and exposes streaming upload (up to 1.5 GB for PS1/N64),
 * custom cover art upload, library listing, and delete endpoints on the home LAN.
 */
class WifiUploadServer(
    private val context: Context,
    private val repository: GameRepository,
    private val port: Int = 8080,
    private val onLibraryChanged: (statusMessage: String) -> Unit,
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
            socket.soTimeout = 120_000
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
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
                    val html = loadUploadHtml()
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", html)
                }
                method == "GET" && path == "/api/library" -> handleLibrary(output)
                method == "GET" && path == "/api/cover" -> handleGetCover(output, query)
                method == "PUT" && (path == "/upload" || path == "/api/upload") ->
                    handleUploadRom(input, output, query, headers)
                method == "PUT" && path == "/api/cover" ->
                    handleUploadCover(input, output, query, headers)
                method == "DELETE" && path == "/api/rom" ->
                    handleDeleteRom(output, query)
                else -> {
                    writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found".toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    private fun handleLibrary(output: OutputStream) {
        val games = repository.loadAllGames()
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val freeBytes = repository.getAvailableStorageBytes()
        val totalBytes = repository.getTotalStorageBytes()

        val sb = StringBuilder(4096)
        sb.append("{")
        sb.append("\"device\":").append(jsonString(deviceName)).append(",")
        sb.append("\"freeBytes\":").append(freeBytes).append(",")
        sb.append("\"totalBytes\":").append(totalBytes).append(",")
        sb.append("\"games\":[")
        games.forEachIndexed { idx, g ->
            if (idx > 0) sb.append(",")
            val hasCover = repository.findUserCoverFile(g.id) != null || g.coverAssetPath != null
            sb.append("{")
            sb.append("\"id\":").append(jsonString(g.id)).append(",")
            sb.append("\"title\":").append(jsonString(g.title)).append(",")
            sb.append("\"system\":").append(jsonString(g.system.id)).append(",")
            sb.append("\"systemLabel\":").append(jsonString(g.system.shortLabel)).append(",")
            sb.append("\"sizeBytes\":").append(g.sizeBytes).append(",")
            sb.append("\"userAdded\":").append(g.isUserAdded).append(",")
            sb.append("\"hasCover\":").append(hasCover)
            sb.append("}")
        }
        sb.append("]}")
        writeJson(output, 200, "OK", sb.toString())
    }

    private fun handleGetCover(output: OutputStream, query: String) {
        val id = parseQuery(query)["id"].orEmpty()
        val file = repository.findUserCoverFile(id)
        if (file == null || !file.isFile) {
            writeResponse(output, 404, "Not Found", "text/plain", ByteArray(0))
            return
        }
        val mime = when (file.extension.lowercase(Locale.ROOT)) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        writeResponse(output, 200, "OK", mime, file.readBytes())
    }

    private fun handleUploadRom(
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
            writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"Kích thước file phải từ 1B đến 1.5 GB"}""")
            return
        }

        val ext = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val system = if (systemId.isNotEmpty() && systemId != "auto") {
            ConsoleSystem.fromId(systemId)
        } else if (ext == "zip" || ext == "bin") {
            null
        } else {
            ConsoleSystem.detectFromExtension(ext)
        }
        if (system == null) {
            writeJson(
                output,
                400,
                "Bad Request",
                """{"ok":false,"error":"Hãy chọn hệ máy cho file .$ext trước khi gửi"}""",
            )
            return
        }

        val boundedStream = BoundedInputStream(input, contentLength)
        runCatching {
            repository.saveUserRomStream(boundedStream, rawName, system)
        }.onSuccess { saved ->
            onLibraryChanged("Đã nhận: ${saved.name} (${system.shortLabel})")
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

    private fun handleUploadCover(
        input: InputStream,
        output: OutputStream,
        query: String,
        headers: Map<String, String>,
    ) {
        val params = parseQuery(query)
        val gameId = params["id"]?.trim().orEmpty()
        val rawName = params["name"]?.trim().orEmpty().ifEmpty { "cover.png" }
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L

        if (gameId.isEmpty() || contentLength <= 0L || contentLength > GameRepository.MAX_COVER_BYTES) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"Ảnh bìa không hợp lệ (tối đa 8 MB)"}""")
            return
        }

        val boundedStream = BoundedInputStream(input, contentLength)
        runCatching {
            repository.saveUserCoverStream(gameId, rawName, boundedStream)
        }.onSuccess {
            onLibraryChanged("Đã cập nhật ảnh bìa")
            writeJson(output, 200, "OK", """{"ok":true}""")
        }.onFailure { err ->
            writeJson(
                output,
                400,
                "Bad Request",
                """{"ok":false,"error":${jsonString(err.message ?: "Lỗi lưu ảnh bìa")}}""",
            )
        }
    }

    private fun handleDeleteRom(output: OutputStream, query: String) {
        val id = parseQuery(query)["id"]?.trim().orEmpty()
        if (id.isEmpty()) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"Thiếu ID game"}""")
            return
        }
        val deleted = repository.deleteUserGameById(id)
        if (deleted) {
            onLibraryChanged("Đã xóa 1 game khỏi TV")
            writeJson(output, 200, "OK", """{"ok":true}""")
        } else {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"Không thể xóa game tích hợp sẵn"}""")
        }
    }

    private fun loadUploadHtml(): ByteArray {
        return runCatching {
            context.assets.open("web/upload.html").use { it.readBytes() }
        }.getOrElse {
            "RetroTV Transfer Portal asset missing".toByteArray(Charsets.UTF_8)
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
            append("Cache-Control: no-store\r\n")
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
}
