package com.saiky.retrotv.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

class GameRepository(private val context: Context) {

    private val gson = Gson()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val userRomsDir: File
        get() = File(context.filesDir, "user_roms").apply { mkdirs() }

    val romsCacheDir: File
        get() = File(context.filesDir, "roms_cache").apply { mkdirs() }

    val savesDir: File
        get() = File(context.filesDir, "saves").apply { mkdirs() }

    val statesDir: File
        get() = File(context.filesDir, "states").apply { mkdirs() }

    val systemDir: File
        get() = File(context.filesDir, "system").apply { mkdirs() }

    fun loadAllGames(): List<GameItem> {
        val bundled = loadBundledGames()
        val user = loadUserGames()
        return (bundled + user).sortedWith(
            compareByDescending<GameItem> { it.lastPlayedAt > 0L }
                .thenBy { it.system.ordinal }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
    }

    fun getBundledTotalBytes(): Long {
        return loadCatalogManifest()?.totalBytes ?: loadBundledGames().sumOf { it.sizeBytes }
    }

    fun markPlayed(gameId: String) {
        prefs.edit().putLong("played_$gameId", System.currentTimeMillis()).apply()
    }

    fun getLastPlayed(gameId: String): Long = prefs.getLong("played_$gameId", 0L)

    fun getPreferredShader(): String = prefs.getString(KEY_SHADER, "SHARP") ?: "SHARP"

    fun setPreferredShader(name: String) {
        prefs.edit().putString(KEY_SHADER, name).apply()
    }

    fun isTurboEnabled(): Boolean = prefs.getBoolean(KEY_TURBO, false)

    fun setTurboEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TURBO, enabled).apply()
    }

    private fun loadCatalogManifest(): CatalogManifest? {
        return runCatching {
            context.assets.open("roms/catalog.json").bufferedReader().use { reader ->
                gson.fromJson(reader, CatalogManifest::class.java)
            }
        }.getOrNull()
    }

    private fun loadBundledGames(): List<GameItem> {
        val manifest = loadCatalogManifest() ?: return emptyList()
        return manifest.games.mapNotNull { entry ->
            val system = ConsoleSystem.fromId(entry.system) ?: return@mapNotNull null
            GameItem(
                id = entry.id,
                title = entry.title,
                system = system,
                path = entry.assetPath,
                entryExt = entry.entryExt,
                sizeBytes = entry.sizeBytes,
                players = entry.players.coerceIn(1, 2),
                source = GameSource.BUNDLED_ASSET,
                license = entry.license,
                author = entry.author,
                description = entry.description,
                lastPlayedAt = getLastPlayed(entry.id),
            )
        }
    }

    private fun loadUserGames(): List<GameItem> {
        val list = mutableListOf<GameItem>()
        for (system in ConsoleSystem.entries) {
            val dir = File(userRomsDir, system.id)
            if (!dir.isDirectory) continue
            dir.listFiles()?.filter { it.isFile }?.forEach { file ->
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in ConsoleSystem.allSupportedRomExtensions) return@forEach
                val id = "user_${sha1Short("${system.id}/${file.name}")}"
                list += GameItem(
                    id = id,
                    title = formatTitle(file.nameWithoutExtension),
                    system = system,
                    path = file.absolutePath,
                    entryExt = ext,
                    sizeBytes = file.length(),
                    players = 2,
                    source = GameSource.USER_FILE,
                    license = "Người dùng tự thêm",
                    lastPlayedAt = getLastPlayed(id),
                )
            }
        }
        return list
    }

    fun preparePlayableRomFile(game: GameItem): File {
        val sourceFile = when (game.source) {
            GameSource.USER_FILE -> File(game.path)
            GameSource.BUNDLED_ASSET -> extractAssetToCache(game)
        }
        require(sourceFile.exists() && sourceFile.length() > 0L) {
            "Không tìm thấy dữ liệu game: ${game.title}"
        }
        return if (sourceFile.extension.equals("zip", ignoreCase = true)) {
            extractSingleRomFromZip(sourceFile, game)
        } else {
            sourceFile
        }
    }

    private fun extractAssetToCache(game: GameItem): File {
        val dir = File(romsCacheDir, game.id).apply { mkdirs() }
        val fileName = game.path.substringAfterLast('/')
        val outFile = File(dir, fileName)
        if (!outFile.exists() || outFile.length() == 0L) {
            context.assets.open(game.path).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
        }
        return outFile
    }

    private fun extractSingleRomFromZip(zipFile: File, game: GameItem): File {
        val outDir = File(romsCacheDir, "${game.id}_rom").apply { mkdirs() }
        val canonicalDir = outDir.canonicalFile

        val existing = outDir.listFiles()?.firstOrNull { file ->
            file.isFile && file.extension.lowercase(Locale.ROOT) in game.system.extensions
        }
        if (existing != null && existing.length() > 0L) {
            return existing
        }

        var foundRom: File? = null
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val safeName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val ext = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (safeName.isNotBlank() && ext in game.system.extensions) {
                        val destFile = File(canonicalDir, safeName).canonicalFile
                        // Guard against Zip Slip
                        require(destFile.path.startsWith(canonicalDir.path + File.separator)) {
                            "Đường dẫn file nén không hợp lệ"
                        }
                        FileOutputStream(destFile).use { out ->
                            zis.copyTo(out)
                        }
                        foundRom = destFile
                        zis.closeEntry()
                        break
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return foundRom ?: error("Không tìm thấy ROM ${game.system.shortLabel} hợp lệ trong ${zipFile.name}")
    }

    fun importRomFromUri(uri: Uri, forcedSystem: ConsoleSystem? = null): Result<File> {
        return runCatching {
            val rawName = queryDisplayName(uri) ?: "game_${System.currentTimeMillis()}.bin"
            val ext = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            require(ext in ConsoleSystem.allSupportedRomExtensions) {
                "Định dạng .$ext chưa hỗ trợ"
            }
            val system = forcedSystem
                ?: ConsoleSystem.detectFromExtension(ext)
                ?: error("Vui lòng chọn hệ máy cho file .$ext")

            context.contentResolver.openInputStream(uri)?.use { input ->
                saveUserRomStream(input, rawName, system)
            } ?: error("Không đọc được file đã chọn")
        }
    }

    fun saveUserRomStream(
        input: InputStream,
        originalName: String,
        system: ConsoleSystem,
    ): File {
        val sanitized = sanitizeFileName(originalName)
        val ext = sanitized.substringAfterLast('.', "").lowercase(Locale.ROOT)
        require(ext in ConsoleSystem.allSupportedRomExtensions) {
            "Định dạng .$ext chưa hỗ trợ"
        }
        val targetDir = File(userRomsDir, system.id).apply { mkdirs() }
        val targetFile = File(targetDir, sanitized)
        val canonicalDir = targetDir.canonicalFile
        require(targetFile.canonicalFile.path.startsWith(canonicalDir.path + File.separator)) {
            "Tên file không hợp lệ"
        }

        var copied = 0L
        val buffer = ByteArray(16 * 1024)
        FileOutputStream(targetFile).use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                copied += read
                if (copied > MAX_SINGLE_ROM_BYTES) {
                    out.close()
                    targetFile.delete()
                    error("File vượt quá giới hạn 64 MB")
                }
                out.write(buffer, 0, read)
            }
        }
        require(copied > 0L) { "File rỗng" }
        return targetFile
    }

    fun deleteUserGame(game: GameItem): Boolean {
        if (game.source != GameSource.USER_FILE) return false
        val file = File(game.path)
        File(romsCacheDir, "${game.id}_rom").deleteRecursively()
        return file.delete()
    }

    fun sramFile(game: GameItem): File = File(savesDir, "${game.id}.srm")

    fun stateFile(game: GameItem, slot: Int = 1): File = File(statesDir, "${game.id}.slot$slot.state")

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun sanitizeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._\\-() ]"), "_")
            .trim()
        return if (base.isEmpty()) "game_${System.currentTimeMillis()}.zip" else base
    }

    private fun formatTitle(raw: String): String {
        return raw
            .replace(Regex("\\s*\\([^)]*\\)"), "")
            .replace(Regex("\\s*\\[[^]]*]"), "")
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifEmpty { raw }
    }

    private fun sha1Short(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFS_NAME = "retrotv_prefs"
        private const val KEY_SHADER = "shader_mode"
        private const val KEY_TURBO = "turbo_enabled"
        const val MAX_SINGLE_ROM_BYTES = 64L * 1024L * 1024L
    }
}
