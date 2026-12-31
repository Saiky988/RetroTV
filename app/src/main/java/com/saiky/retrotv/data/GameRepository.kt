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
            val files = dir.listFiles()?.filter { it.isFile }.orEmpty()

            // For PS1, hide track files (.bin/.img/.sub/.ccd) that are already referenced by a .cue sheet
            val hiddenPsxTracks = if (system == ConsoleSystem.PSX) {
                files.filter { it.extension.equals("cue", ignoreCase = true) }
                    .flatMap { parseCueReferencedFiles(it) }
                    .map { it.lowercase(Locale.ROOT) }
                    .toSet()
            } else {
                emptySet()
            }

            files.forEach { file ->
                val ext = file.extension.lowercase(Locale.ROOT)
                if (ext !in ConsoleSystem.allSupportedRomExtensions) return@forEach
                if (system == ConsoleSystem.PSX) {
                    if (ext in setOf("sub", "ccd", "toc")) return@forEach
                    if (ext in setOf("bin", "img") && file.name.lowercase(Locale.ROOT) in hiddenPsxTracks) {
                        return@forEach
                    }
                    if (ext == "ecm") {
                        val decodedName = file.name.removeSuffix(".ecm").removeSuffix(".ECM").lowercase(Locale.ROOT)
                        if (decodedName in hiddenPsxTracks) return@forEach
                    }
                }
                val id = "user_${sha1Short("${system.id}/${file.name}")}"
                list += GameItem(
                    id = id,
                    title = formatTitle(file.nameWithoutExtension),
                    system = system,
                    path = file.absolutePath,
                    entryExt = ext,
                    sizeBytes = computeGameDisplaySize(file, system),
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

    private fun computeGameDisplaySize(file: File, system: ConsoleSystem): Long {
        if (system == ConsoleSystem.PSX && file.extension.equals("cue", ignoreCase = true)) {
            val dir = file.parentFile ?: return file.length()
            val tracksSize = parseCueReferencedFiles(file).sumOf { refName ->
                resolveTrackFile(dir, refName)?.length() ?: 0L
            }
            return file.length() + tracksSize
        }
        return file.length()
    }

    fun preparePlayableRomFile(
        game: GameItem,
        onStatus: ((String) -> Unit)? = null,
    ): File {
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
        val prepared = if (sourceFile.extension.equals("zip", ignoreCase = true)) {
            extractSingleRomFromZip(sourceFile, game, onStatus)
        } else {
            sourceFile
        }
        return if (game.system == ConsoleSystem.PSX) {
            preparePsxPlayableFile(prepared, game, onStatus)
        } else {
            prepared
        }
    }

    private fun preparePsxPlayableFile(
        file: File,
        game: GameItem,
        onStatus: ((String) -> Unit)?,
    ): File {
        val ext = file.extension.lowercase(Locale.ROOT)
        if (ext == "ecm") {
            val decoded = decodeEcmToCache(file, game, onStatus)
            return preparePsxPlayableFile(decoded, game, onStatus)
        }
        if (ext == "cue") {
            return validateAndPatchCue(file, game, onStatus)
        }
        if (ext == "bin" || ext == "img") {
            // If a matching .cue exists next to it, prefer that .cue
            val dir = file.parentFile
            val matchingCue = dir?.listFiles()?.firstOrNull { candidate ->
                candidate.isFile &&
                    candidate.extension.equals("cue", ignoreCase = true) &&
                    parseCueReferencedFiles(candidate).any { ref ->
                        ref.equals(file.name, ignoreCase = true)
                    }
            }
            if (matchingCue != null) {
                return validateAndPatchCue(matchingCue, game, onStatus)
            }
            // Otherwise generate a clean single-track .cue sidecar so PCSX ReARMed loads reliably
            val sidecarDir = File(romsCacheDir, "${game.id}_cue").apply { mkdirs() }
            val sidecarCue = File(sidecarDir, "${file.nameWithoutExtension}.cue")
            val cueText = buildString {
                appendLine("FILE \"${file.absolutePath}\" BINARY")
                appendLine("  TRACK 01 MODE2/2352")
                appendLine("    INDEX 01 00:00:00")
            }
            sidecarCue.writeText(cueText, Charsets.UTF_8)
            return sidecarCue
        }
        return file
    }

    private fun decodeEcmToCache(
        ecmFile: File,
        game: GameItem,
        onStatus: ((String) -> Unit)?,
    ): File {
        val outDir = File(romsCacheDir, "${game.id}_rom").apply { mkdirs() }
        val baseName = ecmFile.name.removeSuffix(".ecm").removeSuffix(".ECM").ifEmpty {
            "${ecmFile.nameWithoutExtension}.bin"
        }
        val outFile = File(outDir, baseName)
        val doneMarker = File(outDir, ".ecm_ok_${baseName}_${ecmFile.length()}")
        if (doneMarker.exists() && outFile.isFile && outFile.length() > 0L) {
            return outFile
        }
        val requiredFree = (ecmFile.length() * 1.4).toLong() + MIN_FREE_STORAGE_MARGIN_BYTES
        val available = getAvailableStorageBytes()
        require(available > requiredFree) {
            val needMb = requiredFree / (1024L * 1024L)
            val freeMb = available / (1024L * 1024L)
            "Bộ nhớ TV không đủ để giải mã .ecm (cần ~${needMb} MB, còn ${freeMb} MB). Hãy chuyển sang file .chd."
        }
        onStatus?.invoke("Đang giải mã .ecm (chỉ chạy 1 lần đầu)… 0%")
        EcmDecoder.decode(ecmFile, outFile) { pct ->
            onStatus?.invoke("Đang giải mã .ecm (chỉ chạy 1 lần đầu)… $pct%")
        }
        doneMarker.writeText("ok")
        return outFile
    }

    private fun validateAndPatchCue(
        cueFile: File,
        game: GameItem,
        onStatus: ((String) -> Unit)?,
    ): File {
        val dir = cueFile.parentFile ?: error("Không tìm thấy thư mục chứa file .cue")
        val rawLines = runCatching { cueFile.readLines(Charsets.UTF_8) }
            .getOrElse { error("Không đọc được file .cue: ${cueFile.name}") }

        var needsPatch = false
        var foundAnyTrack = false

        for (line in rawLines) {
            val match = CUE_FILE_REGEX.find(line) ?: continue
            foundAnyTrack = true
            val refName = match.groupValues[1].substringAfterLast('/').substringAfterLast('\\')
            var resolved = resolveTrackFile(dir, refName)
            if (resolved == null) {
                // Check for compressed .ecm companion (e.g., Bloody Roar II.bin.ecm)
                val ecmCandidate = resolveTrackFile(dir, "$refName.ecm")
                if (ecmCandidate != null) {
                    resolved = decodeEcmToCache(ecmCandidate, game, onStatus)
                }
            }
            if (resolved == null) {
                error(
                    "Thiếu file đi kèm \"$refName\" của file .cue. " +
                        "Hãy gửi cả file .bin/.bin.ecm và .cue lên TV (hoặc nén chung .zip / dùng .chd).",
                )
            }
            if (resolved.parentFile != dir || resolved.name != refName) {
                needsPatch = true
            }
        }

        if (!foundAnyTrack) {
            error("File .cue \"${cueFile.name}\" không hợp lệ (thiếu dòng FILE).")
        }
        if (!needsPatch) {
            return cueFile
        }
        val patchDir = File(romsCacheDir, "${game.id}_cue").apply { mkdirs() }
        val patchedCue = File(patchDir, cueFile.name)
        val finalLines = rawLines.map { line ->
            val match = CUE_FILE_REGEX.find(line) ?: return@map line
            val refName = match.groupValues[1].substringAfterLast('/').substringAfterLast('\\')
            val resolved = resolveTrackFile(dir, refName)
                ?: resolveTrackFile(dir, "$refName.ecm")?.let { decodeEcmToCache(it, game, onStatus) }
                ?: return@map line
            val suffix = line.substring(match.range.last + 1)
            "FILE \"${resolved.absolutePath}\"$suffix"
        }
        patchedCue.writeText(finalLines.joinToString("\n") + "\n", Charsets.UTF_8)
        return patchedCue
    }

    private fun parseCueReferencedFiles(cueFile: File): List<String> {
        return runCatching {
            cueFile.readLines(Charsets.UTF_8).mapNotNull { line ->
                CUE_FILE_REGEX.find(line)?.groupValues?.getOrNull(1)
                    ?.substringAfterLast('/')
                    ?.substringAfterLast('\\')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }

    private fun resolveTrackFile(dir: File, refName: String): File? {
        val exact = File(dir, refName)
        if (exact.isFile && exact.length() > 0L) return exact

        val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        // Case-insensitive match (common on Linux vs Windows/macOS zips)
        files.firstOrNull { it.name.equals(refName, ignoreCase = true) }?.let { return it }

        // Fallback match for previously uploaded files where v2.0.0 replaced [] with _
        val legacySanitized = refName.replace(Regex("[^A-Za-z0-9._\\-() ]"), "_").trim()
        files.firstOrNull { it.name.equals(legacySanitized, ignoreCase = true) }?.let { return it }

        // Fallback matching stripped basename with same extension
        val refExt = refName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val normRef = refName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        return files.firstOrNull { candidate ->
            candidate.extension.lowercase(Locale.ROOT) == refExt &&
                candidate.name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "") == normRef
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

    private fun extractSingleRomFromZip(
        zipFile: File,
        game: GameItem,
        onStatus: ((String) -> Unit)?,
    ): File {
        val outDir = File(romsCacheDir, "${game.id}_rom").apply { mkdirs() }
        val canonicalDir = outDir.canonicalFile
        val doneMarker = File(outDir, ".extracted_v3_${zipFile.length()}_${zipFile.lastModified()}")

        val allowedExts = game.system.extensions + if (game.system == ConsoleSystem.PSX) {
            setOf("bin", "img", "sub", "ccd", "toc", "mdf", "ecm")
        } else {
            emptySet()
        }

        if (doneMarker.exists()) {
            val cached = pickBestRomInDir(outDir, game.system)
            if (cached != null) return cached
        }

        // Clear incomplete/stale extraction before unpacking
        outDir.listFiles()?.forEach { it.deleteRecursively() }

        onStatus?.invoke("Đang giải nén ${zipFile.name}…")
        runCatching {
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
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }.getOrElse { err ->
            outDir.listFiles()?.forEach { it.deleteRecursively() }
            error("Không giải nén được ${zipFile.name}: ${err.message ?: "file zip lỗi hoặc có mật khẩu"}")
        }

        // Auto-decode any .ecm files inside extracted PS1 zip and delete the .ecm afterward to save TV storage
        if (game.system == ConsoleSystem.PSX) {
            val ecmFiles = outDir.listFiles()?.filter { it.isFile && it.extension.equals("ecm", ignoreCase = true) }.orEmpty()
            for (ecmFile in ecmFiles) {
                val decodedName = ecmFile.name.removeSuffix(".ecm").removeSuffix(".ECM").ifEmpty {
                    "${ecmFile.nameWithoutExtension}.bin"
                }
                val decodedFile = File(outDir, decodedName)
                val requiredFree = (ecmFile.length() * 1.4).toLong() + MIN_FREE_STORAGE_MARGIN_BYTES
                val available = getAvailableStorageBytes()
                require(available > requiredFree) {
                    val needMb = requiredFree / (1024L * 1024L)
                    val freeMb = available / (1024L * 1024L)
                    "Bộ nhớ TV không đủ để giải mã ${ecmFile.name} (cần ~${needMb} MB, còn ${freeMb} MB)."
                }
                onStatus?.invoke("Đang giải mã .ecm (chỉ chạy 1 lần đầu)… 0%")
                EcmDecoder.decode(ecmFile, decodedFile) { pct ->
                    onStatus?.invoke("Đang giải mã .ecm (chỉ chạy 1 lần đầu)… $pct%")
                }
                ecmFile.delete()
            }
        }

        val best = pickBestRomInDir(outDir, game.system)
            ?: error("Không tìm thấy ROM ${game.system.shortLabel} hợp lệ trong ${zipFile.name}")
        doneMarker.writeText("ok")
        return best
    }

    private fun pickBestRomInDir(dir: File, system: ConsoleSystem): File? {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") && it.length() > 0L }.orEmpty()
        if (files.isEmpty()) return null
        if (system == ConsoleSystem.PSX) {
            val priority = listOf("m3u", "cue", "chd", "pbp", "iso", "bin", "img", "ecm")
            for (ext in priority) {
                files.firstOrNull { it.extension.equals(ext, ignoreCase = true) }?.let { return it }
            }
            return null
        }
        return files.firstOrNull { it.extension.lowercase(Locale.ROOT) in system.extensions }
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
        // If deleting a PS1 .cue, also remove its companion .bin/.img/.sub tracks if no other .cue references them
        if (game.system == ConsoleSystem.PSX && file.extension.equals("cue", ignoreCase = true)) {
            val dir = file.parentFile
            if (dir != null) {
                val otherRefs = dir.listFiles()
                    ?.filter { it.isFile && it != file && it.extension.equals("cue", ignoreCase = true) }
                    ?.flatMap { parseCueReferencedFiles(it) }
                    ?.map { it.lowercase(Locale.ROOT) }
                    ?.toSet()
                    .orEmpty()
                parseCueReferencedFiles(file).forEach { ref ->
                    if (ref.lowercase(Locale.ROOT) !in otherRefs) {
                        resolveTrackFile(dir, ref)?.delete()
                    }
                }
            }
        }
        File(romsCacheDir, "${game.id}_rom").deleteRecursively()
        File(romsCacheDir, "${game.id}_cue").deleteRecursively()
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
        // Keep brackets [], parens (), quotes ', commas, &, + so PS1 .cue -> .bin references stay intact
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace("..", "_")
            .replace(Regex("[\\u0000-\\u001F/:*?\"<>|]"), "_")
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
        private val CUE_FILE_REGEX = Regex("""^\s*FILE\s+"([^"]+)"""", RegexOption.IGNORE_CASE)
    }
}
