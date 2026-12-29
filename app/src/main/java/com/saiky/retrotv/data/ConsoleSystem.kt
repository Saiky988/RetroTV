package com.saiky.retrotv.data

enum class ConsoleSystem(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val coreBaseName: String,
    val extensions: Set<String>,
    val accentColorHex: Long,
    val gradientStartHex: Long,
    val gradientEndHex: Long,
    val tabGroup: TabGroup,
) {
    NES(
        id = "nes",
        displayName = "NES (4 nút)",
        shortLabel = "NES",
        coreBaseName = "fceumm",
        extensions = setOf("nes", "fds", "unf", "unif"),
        accentColorHex = 0xFFEF4444,
        gradientStartHex = 0xFF451A1F,
        gradientEndHex = 0xFF1F1118,
        tabGroup = TabGroup.NES,
    ),
    SNES(
        id = "snes",
        displayName = "SNES (Đĩa mềm)",
        shortLabel = "SNES",
        coreBaseName = "snes9x",
        extensions = setOf("sfc", "smc", "fig", "swc"),
        accentColorHex = 0xFFA855F7,
        gradientStartHex = 0xFF2D1B4E,
        gradientEndHex = 0xFF16102A,
        tabGroup = TabGroup.SNES,
    ),
    GENESIS(
        id = "genesis",
        displayName = "Sega Genesis",
        shortLabel = "SEGA",
        coreBaseName = "genesis_plus_gx",
        extensions = setOf("md", "gen", "smd", "bin", "sms", "gg"),
        accentColorHex = 0xFF3B82F6,
        gradientStartHex = 0xFF13294B,
        gradientEndHex = 0xFF0E1628,
        tabGroup = TabGroup.SEGA,
    ),
    GB(
        id = "gb",
        displayName = "Game Boy",
        shortLabel = "GB",
        coreBaseName = "mgba",
        extensions = setOf("gb"),
        accentColorHex = 0xFF22C55E,
        gradientStartHex = 0xFF163B2C,
        gradientEndHex = 0xFF0D1F18,
        tabGroup = TabGroup.HANDHELD,
    ),
    GBC(
        id = "gbc",
        displayName = "Game Boy Color",
        shortLabel = "GBC",
        coreBaseName = "mgba",
        extensions = setOf("gbc"),
        accentColorHex = 0xFF10B981,
        gradientStartHex = 0xFF123B38,
        gradientEndHex = 0xFF0D1F21,
        tabGroup = TabGroup.HANDHELD,
    ),
    GBA(
        id = "gba",
        displayName = "Game Boy Advance",
        shortLabel = "GBA",
        coreBaseName = "mgba",
        extensions = setOf("gba"),
        accentColorHex = 0xFF14B8A6,
        gradientStartHex = 0xFF103B42,
        gradientEndHex = 0xFF0B1E26,
        tabGroup = TabGroup.HANDHELD,
    );

    val coreLibName: String
        get() = "lib${coreBaseName}_libretro_android.so"

    companion object {
        fun fromId(id: String): ConsoleSystem? = entries.firstOrNull {
            it.id.equals(id, ignoreCase = true)
        }

        fun detectFromExtension(extension: String): ConsoleSystem? {
            val ext = extension.lowercase().trimStart('.')
            return entries.firstOrNull { ext in it.extensions }
        }

        val allSupportedRomExtensions: Set<String>
            get() = entries.flatMap { it.extensions }.toSet() + "zip"
    }
}

enum class TabGroup(val label: String) {
    ALL("Tất cả"),
    RECENT("Gần đây"),
    NES("NES"),
    SNES("SNES"),
    SEGA("Sega"),
    HANDHELD("GB / GBA"),
    USER("Đã thêm"),
}
