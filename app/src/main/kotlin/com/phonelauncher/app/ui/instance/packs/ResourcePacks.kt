package com.phonelauncher.app.ui.instance.packs

import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException

/** What the packs page and downloads share about an instance's resource packs. */
object ResourcePacks {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** The resource pack format the instance's game reads; null when unknown. */
    fun gameFormat(paths: LauncherPaths, instance: Instance): Int? {
        val mc = versionId(instance) ?: return null
        return PackFormat.ofGame(File(paths.versionsDir, "$mc/$mc.jar"), mc)
    }

    /** How the instance's game version lists packs in `options.txt`, by the `releaseTime` in its version file. */
    fun packOptions(paths: LauncherPaths, instance: Instance): PackOptions {
        val mc = versionId(instance)
        val releaseTime = mc?.let { File(paths.versionsDir, "$it/$it.json") }?.takeIf { it.isFile }?.let { f ->
            try {
                ((json.parseToJsonElement(f.readText()) as? JsonObject)?.get("releaseTime") as? JsonPrimitive)?.contentOrNull
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        return PackOptions.of(instance.minecraftVersion, releaseTime)
    }

    /**
     * Whether enabling a pack also lists it in `incompatibleResourcePacks`: unless it surely fits [gameFormat]. The game
     * takes a compatible pack off that list on its own, but drops an incompatible one that isn't there.
     */
    fun listAsIncompatible(formats: PackFormats?, gameFormat: Int?): Boolean =
        gameFormat == null || formats?.fits(gameFormat) != true

    /**
     * Enables a pack that was just added, on top of the game's list, like picking it on the game's pack screen. The
     * caller holds the instance's lock.
     */
    fun enableAdded(paths: LauncherPaths, instance: Instance, fileName: String) {
        val gameDir = paths.gameDir(instance.id)
        val file = PackFiles.fileOf(File(gameDir, ContentKind.RESOURCE_PACKS.folder), fileName) ?: return
        val incompatible = listAsIncompatible(PackFiles.read(file).formats, gameFormat(paths, instance))
        val style = packOptions(paths, instance)
        OptionsTxt.update(gameDir) { OptionsTxt.setResourcePack(it, fileName, enabled = true, incompatible, style) }
    }

    private fun versionId(instance: Instance): String? =
        instance.minecraftVersion.takeIf { it.isNotBlank() && '/' !in it && '\\' !in it && !it.startsWith(".") }
}
