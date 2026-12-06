package com.phonelauncher.content.minecraft

import com.phonelauncher.content.files.SafePaths

/** `group:artifact:version[:classifier][@ext]` */
data class MavenCoordinate(
    val group: String,
    val artifact: String,
    val version: String,
    val classifier: String? = null,
    val extension: String = "jar",
) {
    /** Same library regardless of version; used to let a loader's copy replace vanilla's. */
    val key: String get() = listOfNotNull(group, artifact, classifier).joinToString(":")

    val path: String
        get() = buildString {
            append(group.replace('.', '/')).append('/').append(artifact).append('/').append(version).append('/')
            append(artifact).append('-').append(version)
            if (classifier != null) append('-').append(classifier)
            append('.').append(extension)
        }

    companion object {
        fun parse(name: String): MavenCoordinate {
            val (coords, ext) = name.split('@', limit = 2).let { it[0] to it.getOrNull(1) }
            val parts = coords.split(':')
            require(parts.size in 3..4) { "Not a Maven coordinate: $name" }
            return MavenCoordinate(
                group = SafePaths.id(parts[0], "library group"),
                artifact = SafePaths.id(parts[1], "library name"),
                version = SafePaths.id(parts[2], "library version"),
                classifier = parts.getOrNull(3)?.let { SafePaths.id(it, "library classifier") },
                extension = SafePaths.id(ext ?: "jar", "library extension"),
            )
        }
    }
}
