package com.phonelauncher.crashdoctor

/** Mods that only make the game faster, so turning one off costs the player the least when the loader leaves a choice. */
object OptimizationMods {
    private val IDS = setOf(
        "sodium", "sodiumextra", "sodium-extra", "reeses-sodium-options", "indium", "lithium", "phosphor", "starlight", "ferritecore",
        "hydrogen", "krypton", "lazydfu", "smoothboot", "immediatelyfast", "modernfix", "entityculling", "moreculling", "cullleaves",
        "dynamic_fps", "enhancedblockentities", "vmp", "c2me", "noisium", "memoryleakfix", "badoptimizations", "fastload",
        "nvidium", "threadtweak", "scalablelux", "clumps", "saturn", "lithium-forge", "rubidium",
        "embeddium", "ferrite-core", "fastipping", "fast-ip-ping", "nofade", "fastchest", "fast-chest", "betterfpsdist",
    )

    /**
     * The one of [mods] to turn off: the first that is an optimization mod, else the first the loader named. Everything
     * when there is only one.
     */
    fun <T> preferred(mods: List<T>, modId: (T) -> String?): List<T> {
        if (mods.size < 2) return mods
        val pick = mods.firstOrNull { modId(it)?.lowercase() in IDS } ?: mods.first()
        return listOf(pick)
    }
}
