package com.phonelauncher.core.model

import kotlinx.serialization.Serializable

/**
 * A resolved, ready-to-launch version, written by the installer to
 * `<instancesDir>/<instanceId>/launch-profile.json` and read by the engine.
 * Argument lists keep their `${placeholders}`; the engine fills auth, paths, natives and resolution,
 * and puts its own LWJGL jars ahead of [classpath].
 */
@Serializable
data class LaunchProfile(
    val schemaVersion: Int = 1,
    val id: String,
    val minecraftVersion: String,
    val loader: Loader,
    val loaderVersion: String? = null,
    val mainClass: String,
    val javaMajorVersion: Int,
    /** Absolute paths, client jar last. */
    val classpath: List<String>,
    val clientJar: String,
    val libraryDirectory: String,
    val assetsRoot: String,
    val assetIndex: String,
    val gameAssets: String,
    val versionType: String,
    val jvmArgs: List<String>,
    val gameArgs: List<String>,
    val skippedLibraries: List<String> = emptyList(),
) {
    /** False when the instance record names another version or loader than this profile was built for. */
    fun matches(instance: Instance): Boolean = minecraftVersion == instance.minecraftVersion && loader == instance.loader

    companion object {
        const val FILE_NAME = "launch-profile.json"
    }
}
