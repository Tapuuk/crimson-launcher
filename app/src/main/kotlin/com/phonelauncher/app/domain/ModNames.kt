package com.phonelauncher.app.domain

import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModIndex
import kotlinx.coroutines.CancellationException

/** The project's title, else the jar's own mod name; a store's version title is the last resort. */
fun InstalledMod.displayName(jarNames: Map<String, String> = emptyMap()): String =
    metadata?.projectTitle ?: jarNames[fileName] ?: metadata?.name ?: fileName

/** Mod names the jars declare, turned-off jars included, by file name; empty when the jars can't be read. */
suspend fun ModIndex.namesByFile(instance: Instance): Map<String, String> = jarLabels(instance).names

/** The names and versions the jars declare, by file name. */
class JarLabels(val names: Map<String, String> = emptyMap(), val versions: Map<String, String> = emptyMap())

suspend fun ModIndex.jarLabels(instance: Instance): JarLabels = try {
    val all = declared(instance)
    JarLabels(
        names = all.mapNotNull { (file, e) -> e.name?.takeIf { it.isNotBlank() }?.let { file to it } }.toMap(),
        versions = all.mapNotNull { (file, e) -> e.version?.takeIf { it.isNotBlank() }?.let { file to it } }.toMap(),
    )
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    JarLabels()
}
