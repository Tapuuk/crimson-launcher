package com.phonelauncher.app.ui.instance.packs

import com.phonelauncher.engine.launch.GameDefaults
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files
import java.nio.charset.Charset
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * The shader pack a loader runs, kept in its own config the way it saves it from its in-game screen: Iris and Oculus
 * in `config/iris.properties` / `config/oculus.properties` (`shaderPack`, `enableShaders`), OptiFine in
 * `optionsshaders.txt` (`shaderPack`, `OFF` for none). All three read these files as Java properties: Iris and Oculus
 * as Latin-1 with `\u` escapes, OptiFine through a reader in the game's charset, UTF-8, which takes the escapes too and
 * writes names as they are. Only the lines for the keys set here change; the rest of the file stays as it was.
 */
object ShaderConfig {
    private const val PACK = "shaderPack"
    private const val ENABLED = "enableShaders"
    private val NONE = setOf("", "OFF", "(internal)")

    fun path(loader: ShaderLoader): String = when (loader) {
        ShaderLoader.IRIS -> "config/iris.properties"
        ShaderLoader.OCULUS -> "config/oculus.properties"
        ShaderLoader.OPTIFINE -> "optionsshaders.txt"
    }

    /** The pack the loader will run, or null when shaders are off. */
    fun active(gameDir: File, loader: ShaderLoader): String? {
        val p = load(gameDir, loader) ?: return null
        if (loader != ShaderLoader.OPTIFINE && p.getProperty(ENABLED)?.trim() == "false") return null
        return p.getProperty(PACK)?.trim()?.takeIf { it !in NONE }
    }

    /** Runs [fileName], or turns shaders off for null. Iris and Oculus keep the last pack so their in-game toggle brings it back. */
    fun setActive(gameDir: File, loader: ShaderLoader, fileName: String?) = update(gameDir, loader) { text ->
        when {
            loader == ShaderLoader.OPTIFINE -> set(text, PACK, fileName ?: "OFF")
            fileName == null -> set(text, ENABLED, "false")
            else -> set(set(text, PACK, fileName), ENABLED, "true")
        }
    }

    /** Points every loader that runs [from] at [to], after an update gave the pack a new file name. */
    fun rename(gameDir: File, from: String, to: String) = ShaderLoader.entries.forEach { loader ->
        if (load(gameDir, loader)?.getProperty(PACK)?.trim() == from) update(gameDir, loader) { set(it, PACK, to) }
    }

    /** [text] with [key]'s line holding [value], line ending kept; a key the file lacks goes at the end. */
    internal fun set(text: String, key: String, value: String): String {
        val entry = entryLine(key, value)
        var found = false
        val lines = text.split('\n').map { raw ->
            val line = raw.removeSuffix("\r")
            if (keyOf(line) != key) return@map raw
            found = true
            entry + raw.removePrefix(line)
        }
        if (found) return lines.joinToString("\n")
        val eol = if ("\r\n" in text) "\r\n" else "\n"
        return (if (text.isEmpty() || text.endsWith("\n")) text else text + eol) + entry + eol
    }

    private fun keyOf(line: String): String? =
        Properties().apply { load(StringReader(line)) }.stringPropertyNames().singleOrNull()

    private fun entryLine(key: String, value: String): String {
        val out = ByteArrayOutputStream()
        Properties().apply { setProperty(key, value) }.store(out, null)
        return out.toString(Charsets.ISO_8859_1.name()).lines().first { !it.startsWith("#") }
    }

    /** The loader's file, or the modpack's default for it while there is none; see [GameDefaults]. */
    private fun load(gameDir: File, loader: ShaderLoader): Properties? =
        read(gameDir, loader)?.let { text -> Properties().apply { load(StringReader(text)) } }

    private fun read(gameDir: File, loader: ShaderLoader): String? =
        GameDefaults.current(gameDir, path(loader))?.readText(charset(loader))

    private fun charset(loader: ShaderLoader): Charset = if (loader == ShaderLoader.OPTIFINE) Charsets.UTF_8 else Charsets.ISO_8859_1

    private fun update(gameDir: File, loader: ShaderLoader, change: (String) -> String) {
        val f = File(gameDir, path(loader))
        val before = read(gameDir, loader).orEmpty()
        val after = change(before)
        if (after == before) return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            tmp.writeText(after, charset(loader))
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }
}
