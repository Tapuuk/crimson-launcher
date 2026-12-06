package com.phonelauncher.app.domain

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.phonelauncher.app.ui.icons.ImageMemory
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.USER_AGENT
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.net.IconClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

/**
 * Resolves, scales and stores installed mod icons under `filesDir` (Modrinth project icon first, else jar icon).
 */
@Singleton
class ModIcons @Inject constructor(
    private val paths: LauncherPaths,
    private val installer: ModInstaller,
    private val modIndex: ModIndex,
    private val modrinth: ModrinthApi,
    @param:IconClient private val iconClient: OkHttpClient,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val storeDir get() = File(File(paths.root, ROOT_DIR), "store")
    private val jarDir get() = File(File(paths.root, ROOT_DIR), "jar")

    private val memLock = Any()
    private val memCache = object : LinkedHashMap<String, ImageBitmap>(MAX_MEM_ICONS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > MAX_MEM_ICONS
    }

    init {
        ImageMemory.register { synchronized(memLock) { memCache.clear() } }
    }

    private val missingOnModrinth = ConcurrentHashMap.newKeySet<String>()
    private val projectsWithoutIcon = ConcurrentHashMap.newKeySet<String>()

    /** Returns icons already decoded in memory for [mods] without disk or network work. */
    fun cached(mods: List<InstalledMod>): Map<String, ImageBitmap> {
        val out = HashMap<String, ImageBitmap>()
        synchronized(memLock) {
            for (m in mods) {
                val pid = m.metadata?.projectId
                val bmp = (pid?.let { memCache[storeKey(it)] })
                    ?: memCache[jarKey(m.sha1)]
                if (bmp != null) out[m.fileName] = bmp
            }
        }
        return out
    }

    /**
     * Loads cached icons from disk first, identifies unknown Modrinth mods in a batch, persists discovered
     * metadata, then downloads missing store icons and extracts jar icons in the background.
     */
    suspend fun load(
        instance: Instance,
        mods: List<InstalledMod>,
        skipLookupSha1s: Set<String> = emptySet(),
        onIcons: (Map<String, ImageBitmap>) -> Unit,
        onMetadata: (Map<String, ModMetadata>) -> Unit,
    ) {
        if (mods.isEmpty()) return

        val diskStoreLoaded = HashSet<String>()
        val diskJarLoaded = HashSet<String>()
        val diskIcons = withContext(io) {
            val out = HashMap<String, ImageBitmap>()
            for (m in mods) {
                val pid = m.metadata?.projectId
                val storeBmp = pid?.let { loadCachedOrDisk(storeKey(it), storeFile(it)) }
                if (storeBmp != null) {
                    out[m.fileName] = storeBmp
                    diskStoreLoaded += m.fileName
                    continue
                }
                val jarBmp = loadCachedOrDisk(jarKey(m.sha1), jarFile(m.sha1))
                if (jarBmp != null) {
                    out[m.fileName] = jarBmp
                    diskJarLoaded += m.fileName
                }
            }
            out
        }
        if (diskIcons.isNotEmpty()) onIcons(diskIcons)

        val resolved = resolveModrinthMetadata(instance, mods, skipLookupSha1s)
        if (resolved.isNotEmpty()) onMetadata(resolved)

        val updatedMods = mods.map { m -> resolved[m.sha1.lowercase()]?.let { m.copy(metadata = it) } ?: m }
        val modsDir = paths.modsDir(instance.id)
        val gate = Semaphore(PARALLEL)

        coroutineScope {
            val storeTasks = HashMap<String, Deferred<ImageBitmap?>>()
            val jarTasks = HashMap<String, Deferred<ImageBitmap?>>()

            fun storeJob(projectId: String, iconUrl: String): Deferred<ImageBitmap?> =
                storeTasks.getOrPut(projectId) {
                    async { gate.withPermit { ensureStoreIcon(projectId, iconUrl) } }
                }

            fun jarJob(sha1: String, fileName: String): Deferred<ImageBitmap?> =
                jarTasks.getOrPut(sha1.lowercase()) {
                    async { gate.withPermit { ensureJarIcon(modsDir, sha1, fileName) } }
                }

            updatedMods.filter { it.fileName !in diskStoreLoaded }.map { m ->
                async {
                    val pid = m.metadata?.projectId
                    val url = m.metadata?.iconUrl?.takeIf { it.isNotBlank() }
                    val storeBmp = if (pid != null && url != null) storeJob(pid, url).await() else null
                    if (storeBmp != null) {
                        onIcons(mapOf(m.fileName to storeBmp))
                        return@async
                    }
                    if (m.fileName !in diskJarLoaded && m.sha1.isNotBlank()) {
                        val jarBmp = jarJob(m.sha1, m.fileName).await()
                        if (jarBmp != null) onIcons(mapOf(m.fileName to jarBmp))
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun resolveModrinthMetadata(
        instance: Instance,
        mods: List<InstalledMod>,
        skipLookupSha1s: Set<String>,
    ): Map<String, ModMetadata> {
        val unknown = mods.filter { m ->
            val sha1 = m.sha1.lowercase()
            m.metadata?.projectId == null && sha1.isNotBlank() && sha1 !in skipLookupSha1s && sha1 !in missingOnModrinth
        }
        var hashLookupOk = false
        val versionsBySha1 = if (unknown.isEmpty()) {
            emptyMap()
        } else {
            try {
                val out = HashMap<String, ModrinthApi.Version>()
                for (chunk in unknown.map { it.sha1.lowercase() }.distinct().chunked(ModrinthApi.PROJECTS_PER_CALL)) {
                    out += modrinth.versionsForHashes(chunk, "sha1").mapKeys { it.key.lowercase() }
                }
                hashLookupOk = true
                out
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
        }
        if (hashLookupOk) {
            for (m in unknown) {
                val sha1 = m.sha1.lowercase()
                if (sha1 !in versionsBySha1) missingOnModrinth += sha1
            }
        }

        val needIconLookup = mods.filter { m ->
            val meta = m.metadata
            meta?.source == ModSource.MODRINTH &&
                meta.projectId != null &&
                meta.iconUrl == null &&
                meta.projectId !in projectsWithoutIcon &&
                withContext(io) { storeFile(meta.projectId!!)?.isFile != true }
        }

        val projectIds = (versionsBySha1.values.map { it.projectId } + needIconLookup.mapNotNull { it.metadata?.projectId }).distinct()
        var projectsOk = false
        val projectsById = if (projectIds.isEmpty()) {
            emptyMap()
        } else {
            try {
                val result = modrinth.projects(projectIds).associateBy { it.id }
                projectsOk = true
                result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
        }
        if (projectsOk) {
            for (id in projectIds) {
                if (projectsById[id]?.iconUrl.isNullOrBlank()) projectsWithoutIcon += id
            }
        }

        val updated = HashMap<String, ModMetadata>()
        for (m in mods) {
            val sha1 = m.sha1.lowercase()
            val version = versionsBySha1[sha1]
            val projectId = version?.projectId ?: m.metadata?.projectId
            val project = projectId?.let(projectsById::get)
            val iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() } ?: m.metadata?.iconUrl

            val next = when {
                version != null -> {
                    val existing = m.metadata
                    if (existing == null) {
                        val type = project?.projectType?.let(ModrinthRepository::projectTypeNamed)
                        ModrinthRepository.toMetadata(version, type)
                            ?.copy(projectTitle = project?.title, iconUrl = iconUrl)
                            ?: ModMetadata(
                                source = ModSource.MODRINTH,
                                projectId = version.projectId,
                                versionId = version.id,
                                name = project?.title ?: version.name ?: m.fileName,
                                version = version.versionNumber,
                                fileName = m.fileName,
                                sha1 = m.sha1,
                                iconUrl = iconUrl,
                                projectTitle = project?.title,
                            )
                    } else {
                        existing.copy(
                            source = ModSource.MODRINTH,
                            projectId = version.projectId,
                            versionId = existing.versionId ?: version.id,
                            projectTitle = existing.projectTitle ?: project?.title,
                            iconUrl = iconUrl,
                        )
                    }
                }
                m.metadata != null && project != null -> {
                    val existing = m.metadata!!
                    val title = existing.projectTitle ?: project.title.takeIf { it.isNotBlank() }
                    if (iconUrl != existing.iconUrl || title != existing.projectTitle) {
                        existing.copy(iconUrl = iconUrl, projectTitle = title)
                    } else {
                        null
                    }
                }
                else -> null
            }
            if (next != null) updated[sha1] = next
        }

        if (updated.isNotEmpty()) {
            try {
                installer.saveMetadata(instance, updated)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep in-memory updates even if persistence failed.
            }
        }
        return updated
    }

    private suspend fun ensureStoreIcon(projectId: String, iconUrl: String): ImageBitmap? {
        val key = storeKey(projectId)
        val file = storeFile(projectId) ?: return null
        withContext(io) { loadCachedOrDisk(key, file) }?.let { return it }

        val rawBytes = downloadIcon(iconUrl) ?: return null
        return withContext(io) { saveScaled(key, file, rawBytes) }
    }

    private suspend fun ensureJarIcon(modsDir: File, sha1: String, fileName: String): ImageBitmap? {
        val key = jarKey(sha1)
        val file = jarFile(sha1) ?: return null
        withContext(io) { loadCachedOrDisk(key, file) }?.let { return it }

        val jar = withContext(io) {
            File(modsDir, fileName).takeIf { it.isFile }
                ?: File(modsDir, fileName + DISABLED).takeIf { it.isFile }
        } ?: return null
        val rawBytes = modIndex.iconOf(jar) ?: return null
        return withContext(io) { saveScaled(key, file, rawBytes) }
    }

    private suspend fun downloadIcon(url: String): ByteArray? {
        val request = try {
            Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return withContext(io) {
            val call = iconClient.newCall(request)
            coroutineScope {
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
                try {
                    runInterruptible {
                        call.execute().use { response ->
                            if (!response.isSuccessful) return@runInterruptible null
                            val body = response.body
                            if (body.contentLength() > MAX_DOWNLOAD_BYTES) return@runInterruptible null
                            body.byteStream().use { input ->
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    if (out.size() > MAX_DOWNLOAD_BYTES) return@runInterruptible null
                                }
                                out.toByteArray()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                } finally {
                    watcher.cancel()
                }
            }
        }
    }

    private fun loadCachedOrDisk(cacheKey: String, file: File?): ImageBitmap? {
        if (file == null) return null
        synchronized(memLock) { memCache[cacheKey] }?.let { return it }
        if (!file.isFile) return null
        val bmp = try {
            BitmapFactory.decodeFile(file.path)?.asImageBitmap()
        } catch (_: RuntimeException) {
            null
        } ?: return null
        synchronized(memLock) { memCache[cacheKey] = bmp }
        return bmp
    }

    private fun saveScaled(cacheKey: String, target: File, rawBytes: ByteArray): ImageBitmap? {
        val scaled = decodeAndScale(rawBytes) ?: return null
        try {
            AtomicFiles.write(target, scaled.pngBytes)
        } catch (_: Exception) {
            // Still keep the decoded icon in memory for this visit.
        }
        synchronized(memLock) { memCache[cacheKey] = scaled.bitmap }
        return scaled.bitmap
    }

    private fun storeFile(projectId: String): File? =
        runCatching { SafePaths.id(projectId, "projectId") }.getOrNull()?.let { File(storeDir, "$it.png") }

    private fun jarFile(sha1: String): File? =
        sha1.lowercase().takeIf { it.isNotEmpty() }?.let { s ->
            runCatching { SafePaths.id(s, "sha1") }.getOrNull()?.let { File(jarDir, "$it.png") }
        }

    private fun storeKey(projectId: String) = "store:$projectId"
    private fun jarKey(sha1: String) = "jar:${sha1.lowercase()}"

    internal class DecodedIcon(val bitmap: ImageBitmap, val pngBytes: ByteArray)

    companion object {
        const val ICON_PX = 96
        private const val MAX_DECODE_SIDE = 2048
        private const val MAX_MEM_ICONS = 256
        private const val MAX_DOWNLOAD_BYTES = 4L * 1024 * 1024
        private const val PARALLEL = 4
        private const val ROOT_DIR = "mod-icons"
        private const val DISABLED = ".disabled"

        internal fun decodeAndScale(bytes: ByteArray, maxSidePx: Int = ICON_PX): DecodedIcon? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = sampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
            val decoded = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val longest = max(decoded.width, decoded.height)
            val finalBitmap = if (longest > maxSidePx) {
                val w = ((decoded.width.toLong() * maxSidePx) / longest).toInt().coerceAtLeast(1)
                val h = ((decoded.height.toLong() * maxSidePx) / longest).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
            val pngBytes = ByteArrayOutputStream().also { out ->
                if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    finalBitmap.recycle()
                    return null
                }
            }.toByteArray()
            return DecodedIcon(finalBitmap.asImageBitmap(), pngBytes)
        }

        internal fun sampleSize(width: Int, height: Int, maxSidePx: Int = ICON_PX): Int {
            val short = min(width, height)
            val long = max(width, height)
            var sample = 1
            while (short / (sample * 2) >= maxSidePx || long / sample > MAX_DECODE_SIDE) sample *= 2
            return sample
        }
    }
}
