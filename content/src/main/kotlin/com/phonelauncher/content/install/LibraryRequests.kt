package com.phonelauncher.content.install

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.minecraft.ResolvedLibrary
import com.phonelauncher.content.versions.MavenMirrors
import com.phonelauncher.core.model.DownloadRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.File

/** Download requests for [libs] under [librariesDir]; a library without a hash in its JSON takes its Maven .sha1 sidecar. */
internal suspend fun ContentHttp.libraryRequests(libs: List<ResolvedLibrary>, librariesDir: File): List<DownloadRequest> =
    coroutineScope {
        libs.filter { it.url != null }.map { lib ->
            async {
                val url = lib.url!!
                val target = libraryFile(librariesDir, lib)
                val mirrors = MavenMirrors.of(url)
                var sha1 = lib.sha1
                if (sha1 == null && lib.sha512 == null) {
                    val found = mavenHash(url, mirrors)
                    sha1 = found.sha1
                    // Fabric and Quilt libraries have no hash on a mirror; a jar that can't be checked is only used when the host that lists it is down.
                    if (sha1 == null && (found.unreachable == null || mirrors.isEmpty())) throw found.unreachable ?: MissingHashException(lib.name)
                }
                DownloadRequest(url, target.path, sha1, lib.sha512, lib.size, mirrors = mirrors)
            }
        }.awaitAll()
    }

internal fun libraryFile(librariesDir: File, lib: ResolvedLibrary): File = SafePaths.resolve(librariesDir, lib.path, "library path")
