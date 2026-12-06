package com.phonelauncher.engine.runtime

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.RuntimeInUseException
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.LauncherLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.stream.Collectors
import kotlin.coroutines.coroutineContext

/**
 * Downloads and unpacks the pinned Java runtimes into [runtimesDir]/jre<N>.
 * Every native library ends up read-only, because API 37's linker refuses writable .so files.
 */
class RuntimeManager(
    private val runtimesDir: File,
    private val downloadDir: File,
    private val nativeLibDir: File,
    private val http: OkHttpClient,
    private val abi: Abi,
    private val io: CoroutineDispatcher,
    private val archives: List<RuntimeArchive> = RuntimePins.forAbi(abi),
    /** Holds the host that last delivered a runtime; the next download tries it first. */
    private val lastHostFile: File = runtimesDir.resolveSibling("runtime-last-host"),
    /** Connect timeout for an attempt that has another host behind it. */
    private val hopConnectTimeoutMs: Long = HOP_CONNECT_TIMEOUT_MS,
) {
    private val lock = Mutex()
    private val held = MutableStateFlow(false)
    private var leftoversCleaned = false

    fun availableMajors(): List<Int> = archives.map { it.major }.sorted()

    fun installed(): List<JavaRuntime> = archives.mapNotNull { a ->
        val home = homeFor(a)
        if (isInstalled(a)) JavaRuntime(a.name, readMajor(home) ?: a.major, abi, home.absolutePath) else null
    }

    /** The runtime the engine uses for [requiredMajor]; it may not be downloaded yet. Throws NoMatchingRuntimeException. */
    fun runtimeFor(requiredMajor: Int): JavaRuntime {
        val a = archiveFor(requiredMajor)
        return JavaRuntime(a.name, a.major, abi, homeFor(a).absolutePath)
    }

    /** Downloads, verifies and unpacks the runtime for [requiredMajor] unless it is already installed. */
    suspend fun ensureRuntime(requiredMajor: Int, onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }): JavaRuntime =
        holding {
            val a = archiveFor(requiredMajor)
            val home = homeFor(a)
            if (!leftoversCleaned) {
                withContext(io) { deleteLeftovers() }
                leftoversCleaned = true
            }
            if (!isInstalled(a)) withContext(io) { install(a, home, onProgress) }
            JavaRuntime(a.name, readMajor(home) ?: a.major, abi, home.absolutePath)
        }

    /** True while a download or a remove holds the runtimes, so a remove now would wait for it. */
    val busy: StateFlow<Boolean> = held

    private suspend fun <T> holding(block: suspend () -> T): T = lock.withLock {
        held.value = true
        try {
            block()
        } finally {
            held.value = false
        }
    }

    /**
     * Deletes the runtime for exactly [major]. Returns false when it wasn't installed. Throws [RuntimeInUseException] when
     * [inUse] is true; it is asked under the lock, so a launch can't pick the runtime up between the check and the delete.
     * The marker goes first and the folder is moved aside before it is deleted, so a remove cut short leaves a runtime
     * that counts as missing and downloads again.
     */
    suspend fun remove(major: Int, inUse: () -> Boolean = { false }): Boolean = holding {
        if (inUse()) throw RuntimeInUseException()
        val a = archives.firstOrNull { it.major == major } ?: return@holding false
        val home = homeFor(a)
        if (!home.exists()) return@holding false
        withContext(io) {
            val marker = markerFor(home)
            if (marker.exists() && !marker.delete()) throw IOException("Could not delete $marker")
            val doomed = File(runtimesDir, "${a.name}$REMOVING")
            if (!home.renameTo(doomed)) throw IOException("Could not move $home aside")
            deleteTree(doomed)
        }
        true
    }

    private fun deleteLeftovers() {
        runtimesDir.listFiles().orEmpty()
            .filter { it.name.endsWith(REMOVING) || it.name.endsWith(STAGING) }
            .forEach { deleteTree(it) }
    }

    fun archives(): List<RuntimeArchive> = archives.sortedBy { it.major }

    private fun archiveFor(required: Int): RuntimeArchive {
        val major = RuntimePins.select(required, availableMajors())
        return archives.first { it.major == major }
    }

    private fun homeFor(a: RuntimeArchive) = File(runtimesDir, a.name)
    private fun markerFor(home: File) = File(home, MARKER)

    private fun isInstalled(a: RuntimeArchive): Boolean {
        val marker = markerFor(homeFor(a))
        return marker.isFile && marker.readText().trim() == a.sha256
    }

    private suspend fun install(a: RuntimeArchive, home: File, onProgress: (Long, Long) -> Unit) {
        downloadDir.mkdirs()
        val archive = File(downloadDir, "${a.name}-${abi.androidName}.tar.xz")
        val staging = File(runtimesDir, "${a.name}$STAGING")
        try {
            download(a, archive, onProgress)
            coroutineContext.ensureActive()
            deleteTree(staging)
            staging.mkdirs()
            archive.inputStream().use { extractTarXz(it, staging) }
            unpack200(staging)
            postPrepare(staging)
            makeNativeLibsReadOnly(staging)
            File(staging, MARKER).writeText(a.sha256)
            deleteTree(home)
            if (!staging.renameTo(home)) throw IOException("Could not move the runtime into $home")
        } finally {
            archive.delete()
            deleteTree(staging)
        }
    }

    /**
     * Downloads from [RuntimeArchive.url], and from [RuntimeArchive.fallbackUrls] in order, each when the host before it can't be reached.
     * The host that delivered the last runtime goes first. An attempt with a host behind it gives up connecting after
     * [hopConnectTimeoutMs]; the last host keeps the client's own timeouts.
     */
    private suspend fun download(a: RuntimeArchive, target: File, onProgress: (Long, Long) -> Unit) {
        val urls = orderUrls(listOf(a.url) + a.fallbackUrls, rememberedHost())
        var used = urls.first()
        var actual: String? = null
        for ((i, url) in urls.withIndex()) {
            try {
                actual = fetch(a, url, target, onProgress, clientFor(last = i == urls.lastIndex))
                used = url
                break
            } catch (e: IOException) {
                if (i == urls.lastIndex || !e.hostUnreachable()) throw e
                LauncherLog.w("runtime", "${a.name}: ${hostOf(url)} is unreachable (${e::class.java.simpleName}), trying ${hostOf(urls[i + 1])}")
            }
        }
        if (!actual.orEmpty().equals(a.sha256, ignoreCase = true)) {
            target.delete()
            throw HashMismatchException(used, a.sha256, actual.orEmpty())
        }
        remember(used)
        LauncherLog.i("runtime", "${a.name}: downloaded from ${hostOf(used)}, sha256 matches the pin")
    }

    internal fun clientFor(last: Boolean): OkHttpClient =
        if (last) http else http.newBuilder().connectTimeout(hopConnectTimeoutMs, TimeUnit.MILLISECONDS).build()

    private fun rememberedHost(): String? = runCatching { lastHostFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

    private fun remember(url: String) {
        val host = authorityOf(url)
        if (host == rememberedHost()) return
        runCatching { lastHostFile.writeText(host) }.onFailure { LauncherLog.w("runtime", "could not remember ${hostOf(url)}: ${it.message}") }
    }

    private fun hostOf(url: String) = java.net.URI(url).host

    private fun IOException.hostUnreachable() =
        this is ConnectException || this is SocketTimeoutException || this is UnknownHostException || this is NoRouteToHostException

    private suspend fun fetch(a: RuntimeArchive, url: String, target: File, onProgress: (Long, Long) -> Unit, client: OkHttpClient): String {
        val request = Request.Builder().url(url).build()
        return runInterruptible {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Runtime download failed: HTTP ${response.code} for $url")
                val body = response.body
                val total = body.contentLength().takeIf { it > 0 } ?: a.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                body.byteStream().use { input ->
                    FileOutputStream(target).use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (done + n > a.sizeBytes) {
                                throw IOException("Runtime download is larger than its pinned ${a.sizeBytes} bytes: $url")
                            }
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
    }

    private fun unpack200(root: File) {
        val packs = regularFiles(root).filter { it.name.endsWith(".pack") }
        if (packs.isEmpty()) return
        val tool = File(nativeLibDir, "libunpack200.so")
        if (!tool.isFile) throw IOException("libunpack200.so is missing; the Java 8 runtime can't be unpacked")
        for (pack in packs) {
            val jar = File(pack.path.removeSuffix(".pack"))
            val process = ProcessBuilder(tool.absolutePath, "-r", pack.absolutePath, jar.absolutePath)
                .directory(nativeLibDir).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            if (code != 0) throw IOException("unpack200 failed ($code) on ${pack.name}: $output")
        }
    }

    private fun postPrepare(root: File) {
        val libDir = runtimeLibDir(root)
        val ftIn = File(libDir, "libfreetype.so.6")
        val ftOut = File(libDir, "libfreetype.so")
        if (ftIn.exists() && (!ftOut.exists() || ftIn.length() != ftOut.length())) {
            ftOut.delete()
            if (!ftIn.renameTo(ftOut)) throw IOException("Could not rename libfreetype.so.6")
        }
        val xawt = File(nativeLibDir, "libawt_xawt.so")
        if (xawt.isFile) xawt.copyTo(File(libDir, "libawt_xawt.so"), overwrite = true)
        // Java 25's libraries link against the NDK's shared C++ runtime, which the runtime archive does not carry.
        val cxx = File(nativeLibDir, CXX_SHARED)
        if (cxx.isFile && !File(libDir, CXX_SHARED).exists()) cxx.copyTo(File(libDir, CXX_SHARED))
    }

    companion object {
        const val MARKER = ".phonelauncher-runtime"
        private const val REMOVING = ".removing"
        private const val STAGING = ".staging"
        const val CXX_SHARED = "libc++_shared.so"
        const val HOP_CONNECT_TIMEOUT_MS = 5_000L

        /** [urls] with the first one on [preferredHost] moved to the front; the rest keep their order. */
        internal fun orderUrls(urls: List<String>, preferredHost: String?): List<String> {
            val first = preferredHost?.let { h -> urls.firstOrNull { authorityOf(it) == h } } ?: return urls
            return listOf(first) + urls.filter { it != first }
        }

        internal fun authorityOf(url: String): String = java.net.URI(url).authority

        /** `lib/aarch64` or `lib/aarch32` (Java 8 layout) when present, else `lib`. */
        fun runtimeLibDir(home: File): File =
            listOf("lib/aarch64", "lib/aarch32").map { File(home, it) }.firstOrNull { it.isDirectory } ?: File(home, "lib")

        /** Major version from the runtime's `release` file, e.g. JAVA_VERSION="1.8.0_412" gives 8. */
        fun readMajor(home: File): Int? {
            val release = File(home, "release")
            if (!release.isFile) return null
            return parseMajor(release.readText())
        }

        fun parseMajor(releaseText: String): Int? {
            val v = Regex("""JAVA_VERSION="([^"]+)"""").find(releaseText)?.groupValues?.get(1) ?: return null
            val parts = v.split('.', '_', '-', '+')
            return if (parts[0] == "1") parts.getOrNull(1)?.toIntOrNull() else parts[0].toIntOrNull()
        }

        fun extractTarXz(input: InputStream, target: File) {
            val tar = TarReader(XZInputStream(BufferedInputStream(input, 256 * 1024)))
            val symlinks = ArrayList<Pair<File, String>>()
            val hardlinks = ArrayList<Pair<File, File>>()
            while (true) {
                val e = tar.next() ?: break
                val out = TarReader.safeChild(target, e.name)
                when (e.type) {
                    TarReader.Type.DIRECTORY -> out.mkdirs()
                    TarReader.Type.FILE -> {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { tar.copyTo(it) }
                        if (e.mode and 0b001_001_001 != 0) out.setExecutable(true, false)
                    }
                    TarReader.Type.SYMLINK -> symlinks += out to e.linkName
                    TarReader.Type.HARDLINK -> hardlinks += out to TarReader.safeChild(target, e.linkName)
                    TarReader.Type.OTHER -> Unit
                }
            }
            for ((link, source) in hardlinks) {
                link.parentFile?.mkdirs()
                source.copyTo(link, overwrite = true)
            }
            for ((link, dest) in symlinks) {
                link.parentFile?.mkdirs()
                link.delete()
                Files.createSymbolicLink(link.toPath(), File(dest).toPath())
            }
            val root = target.toPath().toRealPath()
            for ((link, dest) in symlinks) {
                val resolved = resolveNoEscape(link.toPath().parent.toRealPath(), Paths.get(dest), root)
                if (resolved == null || !resolved.startsWith(root)) {
                    throw IOException("Tar symlink escapes target: ${link.name} -> $dest")
                }
            }
        }

        /**
         * Where [dest], read from [dir], ends up on disk, following symlinks step by step the way the kernel does,
         * so a ".." after a link counts from the link's target. Null when links loop.
         */
        private fun resolveNoEscape(dir: Path, dest: Path, root: Path, depth: Int = 0): Path? {
            if (depth > 40) return null
            var at = if (dest.isAbsolute) dest.root else dir
            for (part in dest) {
                val name = part.toString()
                at = when (name) {
                    "", "." -> at
                    ".." -> at.parent ?: at
                    else -> {
                        val next = at.resolve(name)
                        if (Files.isSymbolicLink(next)) {
                            resolveNoEscape(at, Files.readSymbolicLink(next), root, depth + 1) ?: return null
                        } else {
                            next
                        }
                    }
                }
            }
            return at
        }

        fun makeNativeLibsReadOnly(root: File) {
            regularFiles(root)
                .filter { isNativeLib(it.name) }
                .forEach { if (!it.setWritable(false, false)) throw IOException("Could not make ${it.name} read-only") }
        }

        fun isNativeLib(name: String): Boolean = name.endsWith(".so") || name.contains(".so.")

        /** Regular files under [root]; symlinks, to files or folders, are neither listed nor entered. */
        private fun regularFiles(root: File): List<File> {
            if (!root.isDirectory) return emptyList()
            return Files.walk(root.toPath()).use { s -> s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.map { it.toFile() }.collect(Collectors.toList()) }
        }

        /** Makes everything under [root] writable for the owner without following symlinks out of it. */
        fun makeWritableRecursively(root: File) {
            if (!Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    dir.toFile().setWritable(true, true)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isSymbolicLink) file.toFile().setWritable(true, true)
                    return FileVisitResult.CONTINUE
                }
            })
        }

        /** Deletes [root] and everything in it. A symlink is deleted itself; whatever it points to is left alone. */
        fun deleteTree(root: File) {
            val path = root.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            makeWritableRecursively(root)
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }
}
