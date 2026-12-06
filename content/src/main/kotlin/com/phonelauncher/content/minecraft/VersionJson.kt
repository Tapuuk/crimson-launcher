package com.phonelauncher.content.minecraft

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class VersionManifest(val latest: Latest? = null, val versions: List<Entry> = emptyList()) {
    @Serializable
    data class Latest(val release: String? = null, val snapshot: String? = null)

    @Serializable
    data class Entry(
        val id: String,
        val type: String,
        val url: String,
        val releaseTime: String,
        val sha1: String,
    )
}

/** Mojang's version JSON; also fits Fabric/Quilt profiles and installed Forge/NeoForge versions. */
@Serializable
data class VersionJson(
    val id: String,
    val inheritsFrom: String? = null,
    val type: String? = null,
    val mainClass: String? = null,
    val minecraftArguments: String? = null,
    val arguments: Arguments? = null,
    val libraries: List<Library> = emptyList(),
    val assetIndex: AssetIndexRef? = null,
    val assets: String? = null,
    val downloads: Map<String, Artifact>? = null,
    val javaVersion: JavaVersionRef? = null,
    val logging: Logging? = null,
)

@Serializable
data class Logging(val client: LoggingConfig? = null)

@Serializable
data class LoggingConfig(val argument: String? = null, val file: LoggingFile? = null, val type: String? = null)

@Serializable
data class LoggingFile(val id: String, val sha1: String, val size: Long? = null, val url: String)

@Serializable
data class Arguments(val game: List<JsonElement> = emptyList(), val jvm: List<JsonElement> = emptyList())

@Serializable
data class Library(
    val name: String,
    val url: String? = null,
    val downloads: LibraryDownloads? = null,
    val rules: List<Rule>? = null,
    val natives: Map<String, String>? = null,
    val sha1: String? = null,
    val sha512: String? = null,
    val size: Long? = null,
)

@Serializable
data class LibraryDownloads(val artifact: Artifact? = null, val classifiers: Map<String, Artifact>? = null)

@Serializable
data class Artifact(val path: String? = null, val url: String? = null, val sha1: String? = null, val size: Long? = null)

@Serializable
data class AssetIndexRef(val id: String, val sha1: String, val size: Long? = null, val totalSize: Long? = null, val url: String)

@Serializable
data class JavaVersionRef(val majorVersion: Int, val component: String? = null)

@Serializable
data class AssetIndex(
    val objects: Map<String, AssetObject> = emptyMap(),
    val virtual: Boolean = false,
    @SerialName("map_to_resources") val mapToResources: Boolean = false,
)

@Serializable
data class AssetObject(val hash: String, val size: Long)

@Serializable
data class Rule(val action: String, val os: OsRule? = null, val features: Map<String, Boolean>? = null)

@Serializable
data class OsRule(val name: String? = null, val version: String? = null, val arch: String? = null)
