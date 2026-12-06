package com.phonelauncher.core.model

/**
 * Where options.txt keeps the frame rate limit: maxFps from Minecraft 1.7 (snapshot 13w36a) on, and fpsLimit in
 * Alpha to 1.6, whose only cap below 120 is Power saver at 35 FPS.
 */
object MaxFps {
    const val KEY = "maxFps"
    const val LEGACY_KEY = "fpsLimit"
    /** fpsLimit's Power saver; 1 is Balanced (120 FPS) and 0 is Max (200 FPS). */
    const val LEGACY_POWER_SAVER = "2"
    const val LEGACY_CAP_FPS = 35

    private val SNAPSHOT = Regex("""^(\d\d)w(\d\d)[a-z~]$""")
    private val ALPHA_OR_BETA = Regex("""^[ab]\d.*""")
    private val NO_OPTION = Regex("""^(rd-|inf-|in-|c\d).*""")
    private val FIRST = MinecraftVersion(listOf(1, 7), null)

    /** The options.txt key for the limit on [minecraftVersion], or null for versions older than Alpha. */
    fun key(minecraftVersion: String): String? {
        MinecraftVersion.parseOrNull(minecraftVersion)?.let { return if (it.copy(qualifier = null) >= FIRST) KEY else LEGACY_KEY }
        SNAPSHOT.matchEntire(minecraftVersion)?.let { m ->
            val (year, week) = m.destructured
            return if (year.toInt() > 13 || (year.toInt() == 13 && week.toInt() >= 36)) KEY else LEGACY_KEY
        }
        if (ALPHA_OR_BETA.matches(minecraftVersion)) return LEGACY_KEY
        if (NO_OPTION.matches(minecraftVersion)) return null
        return KEY
    }

    /** The value that caps [minecraftVersion] at or below [limit] FPS, or null when it has no limit option. */
    fun option(limit: Int, minecraftVersion: String): Pair<String, String>? = when (key(minecraftVersion)) {
        KEY -> KEY to limit.toString()
        LEGACY_KEY -> LEGACY_KEY to LEGACY_POWER_SAVER
        else -> null
    }
}
