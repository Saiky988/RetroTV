package com.saiky.retrotv.data

import android.content.Context
import android.net.Uri
import android.os.StatFs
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

    val userCoversDir: File
        get() = File(context.filesDir, "user_covers").apply { mkdirs() }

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
            compareByDescending<GameItem> { it.isFavorite }
                .thenByDescending { it.lastPlayedAt > 0L }
                .thenByDescending { it.lastPlayedAt }
                .thenBy { it.system.ordinal }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }

    fun getBundledTotalBytes(): Long {
        return loadCatalogManifest()?.totalBytes ?: loadBundledGames().sumOf { it.sizeBytes }
    }

    fun getAvailableStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    fun getTotalStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.totalBytes
        }.getOrDefault(0L)
    }

    fun markPlayed(gameId: String) {
        prefs.edit().putLong("played_$gameId", System.currentTimeMillis()).apply()
    }

    fun getLastPlayed(gameId: String): Long = prefs.getLong("played_$gameId", 0L)

    fun isFavorite(gameId: String): Boolean = prefs.getBoolean("fav_$gameId", false)

    fun setFavorite(gameId: String, favorite: Boolean) {
        prefs.edit().putBoolean("fav_$gameId", favorite).apply()
    }

    fun getPreferredShader(): String = prefs.getString(KEY_SHADER, "SHARP") ?: "SHARP"

    fun setPreferredShader(name: String) {
        prefs.edit().putString(KEY_SHADER, name).apply()
    }

    fun getAspectMode(): String = prefs.getString(KEY_ASPECT, "CORE") ?: "CORE"

    fun setAspectMode(mode: String) {
        prefs.edit().putString(KEY_ASPECT, mode).apply()
    }

    fun isTurboEnabled(): Boolean = prefs.getBoolean(KEY_TURBO, false)

    fun setTurboEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TURBO, enabled).apply()
    }

    fun isStickToDpadEnabled(game: GameItem): Boolean {
        val key = "stick_dpad_${game.id}"
        return if (prefs.contains(key)) {
            prefs.getBoolean(key, game.system.analogToDpadDefault)
        } else {
            game.system.analogToDpadDefault
        }
    }

    fun setStickToDpadEnabled(gameId: String, enabled: Boolean) {
        prefs.edit().putBoolean("stick_dpad_$gameId", enabled).apply()
    }

    fun isDualShockEnabled(gameId: String): Boolean {
        return prefs.getBoolean("dualshock_$gameId", true)
    }

    fun setDualShockEnabled(gameId: String, enabled: Boolean) {
        prefs.edit().putBoolean("dualshock_$gameId", enabled).apply()
    }

    fun isN64HighResEnabled(gameId: String): Boolean {
        return prefs.getBoolean("n64_hires_$gameId", false)
    }

    fun setN64HighResEnabled(gameId: String, enabled: Boolean) {
        prefs.edit().putBoolean("n64_hires_$gameId", enabled).apply()
    }

    fun isNdsStylusEnabled(gameId: String): Boolean {
        return prefs.getBoolean("nds_stylus_$gameId", true)
    }

    fun setNdsStylusEnabled(gameId: String, enabled: Boolean) {
        prefs.edit().putBoolean("nds_stylus_$gameId", enabled).apply()
    }

    fun findUserCoverFile(gameId: String): File? {
        for (ext in listOf("png", "jpg", "jpeg", "webp")) {
            val f = File(userCoversDir, "$gameId.$ext")
            if (f.isFile && f.length() > 0L) return f
        }
        return null
    }

    fun saveUserCoverStream(gameId: String, originalName: String, input: InputStream): File {
        val safeId = gameId.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
        val ext = originalName.substringAfterLast('.', "png").lowercase(Locale.ROOT)
        require(ext in setOf("png", "jpg", "jpeg", "webp")) {
            "Chỉ hỗ trợ ảnh bìa .png, .jpg, .webp"
        }
        // Remove previous cover variants
        listOf("png", "jpg", "jpeg", "webp").forEach { oldExt ->
            File(userCoversDir, "$safeId.$oldExt").delete()
        }
        val dest = File(userCoversDir, "$safeId.$ext")
        var copied = 0L
        val buffer = ByteArray(16 * 1024)
        FileOutputStream(dest).use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                copied += read
                if (copied > MAX_COVER_BYTES) {
                    out.close()
                    dest.delete()
                    error("Ảnh bìa vượt quá 8 MB")
                }
                out.write(buffer, 0, read)
            }
        }
        require(copied > 0L) { "Ảnh bìa rỗng" }
        return dest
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
                coverAssetPath = entry.coverAssetPath,
                license = entry.license,
                author = entry.author,
                description = entry.description,
                lastPlayedAt = getLastPlayed(entry.id),
                isFavorite = isFavorite(entry.id),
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
                    players = if (system in setOf(ConsoleSystem.GB, ConsoleSystem.GBC, ConsoleSystem.GBA, ConsoleSystem.NDS)) 1 else 2,
                    source = GameSource.USER_FILE,
                    license = "Thư viện cá nhân",
                    lastPlayedAt = getLastPlayed(id),
                    isFavorite = isFavorite(id),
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
        // Arcade FBNeo keeps romsets zipped
        if (game.system == ConsoleSystem.FBNEO) {
            return sourceFile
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
                    input.copyTo(output, bufferSize = 64 * 1024)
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
        val allowedExts = game.system.extensions + if (game.system == ConsoleSystem.PSX) setOf("bin") else emptySet()
        ZipInputStream(zipFile.inputStream().buffered(64 * 1024)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val safeName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val ext = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (safeName.isNotBlank() && ext in allowedExts) {
                        val destFile = File(canonicalDir, safeName).canonicalFile
                        require(destFile.path.startsWith(canonicalDir.path + File.separator)) {
                            "Đường dẫn file nén không hợp lệ"
                        }
                        FileOutputStream(destFile).use { out ->
                            zis.copyTo(out, bufferSize = 64 * 1024)
                        }
                        if (foundRom == null || ext == "cue" || ext == "m3u" || ext == "chd") {
                            foundRom = destFile
                        }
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
                ?: (if (ext == "zip" || ext == "bin") null else ConsoleSystem.detectFromExtension(ext))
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

        val freeBytes = getAvailableStorageBytes()
        require(freeBytes > MIN_FREE_STORAGE_MARGIN_BYTES) {
            "Bộ nhớ TV gần đầy, không đủ chỗ lưu file"
        }

        var copied = 0L
        val buffer = ByteArray(64 * 1024)
        FileOutputStream(targetFile).use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                copied += read
                if (copied > MAX_SINGLE_ROM_BYTES) {
                    out.close()
                    targetFile.delete()
                    error("File vượt quá giới hạn 1.5 GB")
                }
                out.write(buffer, 0, read)
            }
        }
        require(copied > 0L) { "File rỗng" }
        return targetFile
    }

    fun deleteUserGameById(gameId: String): Boolean {
        val game = loadUserGames().firstOrNull { it.id == gameId } ?: return false
        return deleteUserGame(game)
    }

    fun deleteUserGame(game: GameItem): Boolean {
        if (game.source != GameSource.USER_FILE) return false
        val file = File(game.path)
        File(romsCacheDir, "${game.id}_rom").deleteRecursively()
        listOf("png", "jpg", "jpeg", "webp").forEach { ext ->
            File(userCoversDir, "${game.id}.$ext").delete()
        }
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
        private const val KEY_ASPECT = "aspect_mode"
        private const val KEY_TURBO = "turbo_enabled"
        const val MAX_SINGLE_ROM_BYTES = 1536L * 1024L * 1024L // 1.5 GB for PS1 CHD/PBP/ISO
        const val MAX_COVER_BYTES = 8L * 1024L * 1024L
        private const val MIN_FREE_STORAGE_MARGIN_BYTES = 64L * 1024L * 1024L
    }
}
