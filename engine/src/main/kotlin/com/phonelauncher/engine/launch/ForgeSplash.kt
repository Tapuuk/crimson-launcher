package com.phonelauncher.engine.launch

import java.io.File

/**
 * Forge 1.7.10 to 1.12.2 draws its loading screen from a second thread with a shared GL context. On Android that
 * leaves the game's own textures black (terrain, text, hearts), and on 1.7.10 the render thread has no current context
 * while the splash runs, so the loading screen's framebuffer check returns 0. The launcher keeps the splash off.
 */
object ForgeSplash {
    private val TWEAKERS = setOf(
        "net.minecraftforge.fml.common.launcher.FMLTweaker",
        "cpw.mods.fml.common.launcher.FMLTweaker",
    )
    private const val FILE = "config/splash.properties"
    private val ENABLED = Regex("""^\s*enabled\s*=.*$""", RegexOption.MULTILINE)

    fun applies(argv: List<String>) = argv.any { it in TWEAKERS }

    fun turnOff(gameDir: File) {
        val file = File(gameDir, FILE)
        val text = file.takeIf { it.isFile }?.readText()
        val out = when {
            text == null -> "enabled=false\n"
            ENABLED.containsMatchIn(text) -> ENABLED.replace(text, "enabled=false")
            else -> text.trimEnd() + "\nenabled=false\n"
        }
        if (out == text) return
        file.parentFile?.mkdirs()
        file.writeText(out)
    }
}
