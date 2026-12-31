package com.saiky.retrotv.data

import com.google.gson.annotations.SerializedName

data class CatalogManifest(
    @SerializedName("version") val version: Int = 2,
    @SerializedName("generatedAt") val generatedAt: String = "",
    @SerializedName("totalBytes") val totalBytes: Long = 0L,
    @SerializedName("games") val games: List<CatalogEntry> = emptyList(),
)

data class CatalogEntry(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("system") val system: String,
    @SerializedName("assetPath") val assetPath: String,
    @SerializedName("entryExt") val entryExt: String,
    @SerializedName("coverAssetPath") val coverAssetPath: String? = null,
    @SerializedName("sizeBytes") val sizeBytes: Long = 0L,
    @SerializedName("players") val players: Int = 1,
    @SerializedName("license") val license: String = "",
    @SerializedName("author") val author: String = "",
    @SerializedName("description") val description: String = "",
)

enum class GameSource {
    BUNDLED_ASSET,
    USER_FILE,
}

data class GameItem(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val path: String,
    val entryExt: String,
    val sizeBytes: Long,
    val players: Int,
    val source: GameSource,
    val coverAssetPath: String? = null,
    val license: String = "",
    val author: String = "",
    val description: String = "",
    val lastPlayedAt: Long = 0L,
    val isFavorite: Boolean = false,
) {
    val isUserAdded: Boolean
        get() = source == GameSource.USER_FILE

    fun displaySize(): String {
        return when {
            sizeBytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", sizeBytes / (1024f * 1024f * 1024f))
            sizeBytes >= 1024L * 1024L -> String.format("%.1f MB", sizeBytes / (1024f * 1024f))
            sizeBytes >= 1024L -> "${sizeBytes / 1024L} KB"
            else -> "$sizeBytes B"
        }
    }

    fun shortSubtitle(): String {
        if (description.isNotBlank()) return description
        return if (isUserAdded) {
            "Game đã thêm từ bộ nhớ / Wi-Fi (${entryExt.uppercase()})."
        } else {
            "${system.displayName} • ${if (players >= 2) "1–2 người chơi" else "1 người chơi"}"
        }
    }
}
