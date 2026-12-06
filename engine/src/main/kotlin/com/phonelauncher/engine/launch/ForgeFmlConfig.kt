package com.phonelauncher.engine.launch

import com.phonelauncher.core.model.Loader
import java.io.File

/**
 * Forge 1.17.x writes a config/fml.toml without defaultConfigPath, then adds the key while it iterates the config,
 * which throws ConcurrentModificationException on Java 17. A file that already has every key is left alone by it.
 */
object ForgeFmlConfig {
    private val VERSIONS = setOf("1.17", "1.17.1")

    const val CONTENT = "splashscreen = true\nmaxThreads = -1\nversionCheck = true\ndefaultConfigPath = \"defaultconfigs\"\n"

    fun needed(loader: Loader, minecraftVersion: String) = loader == Loader.FORGE && minecraftVersion in VERSIONS

    fun prepare(gameDir: File, loader: Loader, minecraftVersion: String) {
        if (!needed(loader, minecraftVersion)) return
        val file = File(gameDir, "config/fml.toml")
        if (file.exists()) return
        file.parentFile.mkdirs()
        file.writeText(CONTENT)
    }
}
