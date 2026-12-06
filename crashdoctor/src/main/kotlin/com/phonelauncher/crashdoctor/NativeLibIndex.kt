package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** Which native libraries each enabled mod jar ships, by jar file name. */
fun interface NativeLibIndex {
    suspend fun libs(instance: Instance): Map<String, Set<String>>
}

@Singleton
class JarNativeLibIndex @Inject constructor(
    private val paths: LauncherPaths,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : NativeLibIndex {
    override suspend fun libs(instance: Instance): Map<String, Set<String>> = withContext(io) {
        paths.modsDir(instance.id).listFiles { f -> f.isFile && f.name.endsWith(".jar") }.orEmpty().associate { jar ->
            jar.name to runCatching { soNames(jar) }.getOrDefault(emptySet())
        }.filterValues { it.isNotEmpty() }
    }

    private fun soNames(jar: File): Set<String> = ZipFile(jar).use { zip ->
        zip.entries().asSequence().map { it.name.substringAfterLast('/') }.filter { it.endsWith(".so") }.toSet()
    }
}
