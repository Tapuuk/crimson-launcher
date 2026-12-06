package com.phonelauncher.compat.scan

import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

fun interface ScanClock {
    fun nanoTime(): Long
}

internal enum class NativeKind { DLL, DYLIB, JNILIB, SO }

internal data class NativeLib(
    val path: String,
    val kind: NativeKind,
    val elfMachine: Int?,
    val isDesktopGlibc: Boolean = false,
)

internal data class ClassVersionHit(val major: Int, val className: String)

/** Everything the deep scan learned from one jar, nested jars included. */
internal data class JarFacts(
    val sizeBytes: Long,
    val sha1: String?,
    val descriptors: List<ModDescriptor>,
    /** Mod ids declared by nested jars (and their provides), which satisfy dependencies. */
    val nestedModIds: Set<String>,
    /** Version declared by each nested mod id, so rules check nested mods against their own version. */
    val nestedModVersions: Map<String, String?> = emptyMap(),
    val manifest: Map<String, String>,
    val classCount: Int,
    val unreadableClasses: Int,
    val maxClassVersion: ClassVersionHit?,
    val maxNestedClassVersion: ClassVersionHit?,
    /** "4.5" -> a class that references GL45. */
    val glVersions: Map<String, String>,
    val openGlRef: String?,
    val awtRef: String?,
    val inputLibRef: String?,
    val natives: List<NativeLib>,
    val mixinConfigs: List<MixinConfig>,
    val declaredMixinConfigs: List<String>,
    val renderTouchingClasses: Set<String>,
    val packages: Set<String>,
    val partial: Boolean,
    val notAZip: Boolean,
    /** Part of the jar could not be read (truncated, corrupt or hostile), as opposed to running out of time. */
    val damaged: Boolean = false,
    val textBytesKept: Long = 0,
    /** Required Java versions of the mods nested jars declare, with the loaders each descriptor is read by. */
    val nestedJava: List<NestedJavaNeed> = emptyList(),
    val sdl3Ref: String? = null,
    val desktopFrameworkRef: String? = null,
    val oldJnaVersion: String? = null,
)

internal class NestedJavaNeed(val loaders: Set<Loader>, val dependency: DeclaredDependency)

/**
 * Streams a jar entry by entry. Never loads or runs mod code: class files are read as bytes and
 * only their constant pool is parsed. Stops when the budget runs out and marks the result partial.
 */
@Singleton
class JarScanner @Inject constructor(private val clock: ScanClock) {

    internal enum class Mode { FULL, INDEX }

    /**
     * Never throws for a bad jar: any read or parse failure gives a partial result. Only
     * cancellation of [job] escapes, as a CancellationException.
     */
    internal fun scan(
        jar: File,
        budgetNanos: Long = DEFAULT_BUDGET_NANOS,
        mode: Mode = Mode.FULL,
        job: Job? = null,
        maxInflatedBytes: Long = MAX_INFLATED_BYTES,
    ): JarFacts {
        val c = Collector(clock.nanoTime() + budgetNanos, mode, job, maxInflatedBytes)
        val digest = MessageDigest.getInstance("SHA-1")
        try {
            val usedZipFile = scanWithZipFile(jar, c, digest)
            if (!usedZipFile) {
                Budgeted(DigestInputStream(jar.inputStream().buffered(BUF), digest), c).use { input ->
                    walk(input, c, depth = 0)
                    if (c.entries == 0) {
                        c.notAZip = true
                        c.partial = true
                    }
                    if (!c.partial) {
                        val buf = ByteArray(BUF)
                        while (input.read(buf) >= 0) Unit
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Deadline) {
            c.partial = true
        } catch (_: ZipException) {
            c.notAZip = c.entries == 0
            c.damage()
        } catch (_: IOException) {
            c.damage()
        } catch (_: RuntimeException) {
            c.damage()
        } catch (_: StackOverflowError) {
            c.damage()
        }
        val sha1 = if (c.partial) null else digest.digest().joinToString("") { "%02x".format(it) }
        return c.result(jar.length(), sha1)
    }

    /** Reads the mod's icon bytes declared by its descriptor inside [jar], or null when none is named or readable. */
    fun readIcon(jar: File): ByteArray? {
        if (!jar.isFile) return null
        val zip = try {
            ZipFile(jar)
        } catch (_: IOException) {
            return null
        }
        return zip.use { zf ->
            val c = Collector(clock.nanoTime() + ICON_BUDGET_NANOS, Mode.INDEX, job = null, MAX_INFLATED_BYTES)
            var byNormalizedName: Map<String, java.util.zip.ZipEntry>? = null
            fun findEntry(name: String): java.util.zip.ZipEntry? {
                zf.getEntry(name)?.takeIf { !it.isDirectory }?.let { return it }
                val map = byNormalizedName ?: buildMap {
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        c.checkTime()
                        val e = entries.nextElement()
                        if (!e.isDirectory) putIfAbsent(normalizeEntryName(e.name), e)
                    }
                }.also { byNormalizedName = it }
                return map[name]
            }
            try {
                for ((metaName, parse) in ICON_DESCRIPTORS) {
                    val metaEntry = findEntry(metaName) ?: continue
                    val text = Budgeted(zf.getInputStream(metaEntry), c, countInflated = true).use { inp ->
                        readText(inp, c)
                    } ?: continue
                    val rawPath = parse(text)?.iconPath ?: continue
                    val path = Descriptors.normalizeIconPath(rawPath) ?: continue
                    val iconEntry = findEntry(path) ?: continue
                    if (iconEntry.size > MAX_ICON_BYTES) continue
                    val bytes = Budgeted(zf.getInputStream(iconEntry), c, countInflated = true).use { inp ->
                        readUpTo(inp, MAX_ICON_BYTES + 1, c)
                    }
                    if (bytes.isNotEmpty() && bytes.size <= MAX_ICON_BYTES) return@use bytes
                }
                null
            } catch (_: Deadline) {
                null
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    /**
     * Uses random-access [ZipFile] for top-level jars so descriptors and MANIFEST.MF are read
     * before any `.class` or mixin `.json` entries. Returns false if the file lacks a valid central
     * directory (e.g., truncated or local-header-only zip) so the caller falls back to streaming.
     */
    private fun scanWithZipFile(jar: File, c: Collector, digest: MessageDigest): Boolean {
        val zf = try {
            ZipFile(jar)
        } catch (_: ZipException) {
            return false
        }
        zf.use { zip ->
            val allEntries = zip.entries().toList()
            if (allEntries.isEmpty()) {
                c.notAZip = true
                c.partial = true
                return true
            }
            val seenMeta = HashSet<String>()
            var hasOptifineTweaker = false
            // Pass 1: descriptors, MANIFEST.MF, jarjar metadata, JNA pom.properties
            c.checkTime()
            for (entry in allEntries) {
                if (entry.isDirectory) continue
                val name = normalizeEntryName(entry.name)
                if (name == OPTIFINE_TWEAKER) hasOptifineTweaker = true
                if (name == JNA_POM_PROPERTIES) {
                    c.checkTime()
                    Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                        readText(inp, c)?.let { c.checkJnaPom(it) }
                    }
                }
                if (name in META_FILES || name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) {
                    if (!seenMeta.add(name.uppercase())) continue
                    c.checkTime()
                    Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                        val text = readText(inp, c) ?: continue
                        handleMetaFile(name, text, c, top = true)
                    }
                }
            }
            c.flushToml(top = true)

            // Pass 2: classes, mixin configs, natives, nested jars
            for (entry in allEntries) {
                c.checkTime()
                c.entries++
                if (entry.isDirectory) continue
                val name = normalizeEntryName(entry.name)
                val lower = name.lowercase()
                when {
                    lower.endsWith(".class") -> {
                        val versioned = name.startsWith("META-INF/versions/")
                        if (c.mode == Mode.INDEX && (versioned || c.modernSeen)) {
                            recordIndexClassName(name, c)
                        } else {
                            Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                                onClass(inp, name, c, top = true)
                            }
                        }
                    }
                    lower.endsWith(".jar") -> if (0 < MAX_DEPTH) {
                        c.nestedDepth++
                        try {
                            Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                                walk(inp, c, depth = 1)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            c.damaged = true
                        } catch (e: RuntimeException) {
                            if (e is Deadline) throw e
                            c.damaged = true
                        } finally {
                            c.clearDepth(c.nestedDepth)
                            c.nestedDepth--
                        }
                    }
                    lower.endsWith(".dll") -> c.natives += NativeLib(name, NativeKind.DLL, null)
                    lower.endsWith(".dylib") -> c.natives += NativeLib(name, NativeKind.DYLIB, null)
                    lower.endsWith(".jnilib") -> c.natives += NativeLib(name, NativeKind.JNILIB, null)
                    SO_FILE.containsMatchIn(lower) -> {
                        Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                            c.natives += readSoNative(name, inp, c)
                        }
                    }
                    lower.endsWith(".json") && (lower.contains("mixin") || name in c.declaredMixins) &&
                        name !in c.jsonFiles -> {
                        Budgeted(zip.getInputStream(entry), c, countInflated = true).use { inp ->
                            readText(inp, c, MAX_JSON)?.let { c.jsonFiles[name] = it }
                        }
                    }
                }
            }
            if (hasOptifineTweaker && c.topDescriptors.none { it.modId.equals("optifine", ignoreCase = true) }) {
                c.addDescriptor(ModDescriptor(DescriptorFormat.LEGACY_FORGE, modId = "optifine", version = null, name = "OptiFine"), top = true)
            }
        }
        if (!c.partial) {
            jar.inputStream().buffered(BUF).use { inp ->
                val buf = ByteArray(BUF)
                while (true) {
                    c.checkTime()
                    val n = inp.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
        }
        return true
    }

    private fun handleMetaFile(name: String, text: String, c: Collector, top: Boolean) {
        when (name) {
            "fabric.mod.json" -> Descriptors.fabric(text)?.let { c.addDescriptor(it, top) }
            "quilt.mod.json" -> Descriptors.quilt(text)?.let { c.addDescriptor(it, top) }
            "META-INF/mods.toml" -> c.pendingToml(false, text)
            "META-INF/neoforge.mods.toml" -> c.pendingToml(true, text)
            "mcmod.info" -> Descriptors.legacyForge(text)?.let { c.addDescriptor(it, top) }
            JARJAR_METADATA -> c.nestedIds += Descriptors.jarJarArtifacts(text)
            else -> c.addManifest(Descriptors.manifest(text), top)
        }
    }

    private fun normalizeEntryName(raw: String): String {
        var s = raw
        while (s.startsWith("./") || s.startsWith("/")) {
            s = if (s.startsWith("./")) s.substring(2) else s.substring(1)
        }
        return s
    }

    private fun recordIndexClassName(name: String, c: Collector) {
        val versioned = name.startsWith("META-INF/versions/")
        val path = if (versioned) name.substringAfter('/').substringAfter('/').substringAfter('/') else name
        c.classCount++
        val pkg = path.substringBeforeLast('/', "").replace('/', '.')
        if (pkg.isNotEmpty() && !versioned) c.packages += pkg
    }

    private fun walk(raw: InputStream, c: Collector, depth: Int) {
        val zip = BudgetedZip(NonClosing(raw), c)
        try {
            walkEntries(zip, c, depth)
        } finally {
            c.clearDepth(c.nestedDepth)
            try {
                zip.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun walkEntries(zip: ZipInputStream, c: Collector, depth: Int) {
        val top = depth == 0
        val seenMeta = HashSet<String>()
        var hasOptifineTweaker = false
        while (true) {
            c.checkTime()
            val entry = zip.nextEntry ?: break
            c.entries++
            if (entry.isDirectory) continue
            val name = normalizeEntryName(entry.name)
            val lower = name.lowercase()
            if (top && name == OPTIFINE_TWEAKER) hasOptifineTweaker = true
            when {
                lower.endsWith(".class") -> onClass(zip, name, c, top)
                lower.endsWith(".jar") -> if (depth < MAX_DEPTH) {
                    c.nestedDepth++
                    try {
                        walk(zip, c, depth + 1)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        // a broken nested jar should not hide the rest of the outer jar
                        c.damaged = true
                    } catch (e: RuntimeException) {
                        if (e is Deadline) throw e
                        c.damaged = true
                    } finally {
                        c.clearDepth(c.nestedDepth)
                        c.nestedDepth--
                    }
                }
                lower.endsWith(".dll") -> c.natives += NativeLib(name, NativeKind.DLL, null)
                lower.endsWith(".dylib") -> c.natives += NativeLib(name, NativeKind.DYLIB, null)
                lower.endsWith(".jnilib") -> c.natives += NativeLib(name, NativeKind.JNILIB, null)
                SO_FILE.containsMatchIn(lower) -> c.natives += readSoNative(name, zip, c)
                name == JNA_POM_PROPERTIES -> readText(zip, c)?.let { c.checkJnaPom(it) }
                name in META_FILES || name.equals("META-INF/MANIFEST.MF", ignoreCase = true) -> {
                    // a zip may repeat an entry name; only the first copy of each descriptor counts
                    if (!seenMeta.add(name.uppercase())) continue
                    val text = readText(zip, c) ?: continue
                    handleMetaFile(name, text, c, top)
                }
                lower.endsWith(".json") && (lower.contains("mixin") || name in c.declaredMixins) &&
                    name !in c.jsonFiles -> readText(zip, c, MAX_JSON)?.let { c.jsonFiles[name] = it }
            }
        }
        c.flushToml(top)
        if (top && hasOptifineTweaker && c.topDescriptors.none { it.modId.equals("optifine", ignoreCase = true) }) {
            c.addDescriptor(ModDescriptor(DescriptorFormat.LEGACY_FORGE, modId = "optifine", version = null, name = "OptiFine"), top = true)
        }
    }

    private fun readSoNative(name: String, input: InputStream, c: Collector): NativeLib {
        val first = readUpTo(input, ELF_INSPECT_BYTES, c)
        val machine = Elf.machine(first)
        if (machine != Elf.EM_AARCH64 && machine != Elf.EM_ARM) {
            return NativeLib(name, NativeKind.SO, machine, false)
        }
        var hasGlibc = GLIBC_MARKERS.any { first.containsAscii(it) }
        var hasBionic = BIONIC_MARKERS.any { first.containsAscii(it) }
        // Large .so files place .dynstr past 64 KB; scan remaining chunks with overlap up to ELF_MAX_SCAN_BYTES.
        if (first.size == ELF_INSPECT_BYTES && !hasBionic) {
            val overlap = 64
            val chunk = ByteArray(BUF)
            val window = ByteArray(overlap + BUF)
            var tailLen = minOf(overlap, first.size)
            System.arraycopy(first, first.size - tailLen, window, 0, tailLen)
            var scanned = first.size
            while (scanned < ELF_MAX_SCAN_BYTES && !hasBionic) {
                c.checkTime()
                val n = input.read(chunk, 0, minOf(chunk.size, ELF_MAX_SCAN_BYTES - scanned))
                if (n <= 0) break
                scanned += n
                System.arraycopy(chunk, 0, window, tailLen, n)
                val len = tailLen + n
                if (!hasGlibc && GLIBC_MARKERS.any { window.containsAscii(it, len) }) hasGlibc = true
                if (BIONIC_MARKERS.any { window.containsAscii(it, len) }) hasBionic = true
                tailLen = minOf(overlap, len)
                System.arraycopy(window, len - tailLen, window, 0, tailLen)
            }
        }
        return NativeLib(name, NativeKind.SO, machine, hasGlibc && !hasBionic)
    }

    private fun onClass(zip: InputStream, name: String, c: Collector, top: Boolean) {
        val versioned = name.startsWith("META-INF/versions/")
        val path = if (versioned) name.substringAfter('/').substringAfter('/').substringAfter('/') else name
        c.classCount++
        val pkg = path.substringBeforeLast('/', "").replace('/', '.')
        if (pkg.isNotEmpty() && !versioned) c.packages += pkg
        if (c.mode == Mode.INDEX) {
            if (top && !versioned && !c.modernSeen) {
                val bytes = readUpTo(zip, MAX_CLASS, c)
                if (bytes.containsAscii(REQUIRED_MARKER)) ClassFileReader.read(bytes)?.let { c.legacy(it.utf8) }
            }
            return
        }
        val bytes = readUpTo(zip, MAX_CLASS, c)
        val info = ClassFileReader.read(bytes)
        if (info == null) {
            c.unreadable++
            return
        }
        val className = info.className ?: path.removeSuffix(".class")
        if (!versioned && !path.endsWith("module-info.class")) {
            val hit = ClassVersionHit(info.major, className)
            if (top) {
                if (c.maxTop == null || info.major > c.maxTop!!.major) c.maxTop = hit
            } else if (c.maxNested == null || info.major > c.maxNested!!.major) c.maxNested = hit
        }
        if (top && !versioned && bytes.containsAscii(REQUIRED_MARKER)) c.legacy(info.utf8)
        val dottedName = className.replace('/', '.')
        val isShaded = SHADED_PACKAGES.any { className.startsWith(it) || className.contains("/$it") }
        val hasGlCapabilities = "org/lwjgl/opengl/GLCapabilities" in info.classRefs
        if (hasGlCapabilities) c.hasGlCapabilities = true
        val hasHeadlessGuard = "java/awt/GraphicsEnvironment" in info.classRefs || "java/awt/HeadlessException" in info.classRefs
        val hasDesktopGuard = hasHeadlessGuard || "isDesktopSupported" in info.utf8
        val hasOsGuard = "org/lwjgl/system/Platform" in info.classRefs || "net/minecraft/Util\$OS" in info.classRefs || "net/minecraft/util/Util\$OperatingSystem" in info.classRefs
        for (ref in info.classRefs) {
            if (ref.startsWith("org/lwjgl/opengl/")) {
                if (!isShaded && c.openGlRef == null) c.openGlRef = className
                GL_CLASS.matchEntire(ref)?.let { m ->
                    val glMajor = m.groupValues[1].toInt()
                    if (!(glMajor == 4 && hasGlCapabilities)) {
                        c.glVersions.getOrPut("${m.groupValues[1]}.${m.groupValues[2]}") { className }
                    }
                }
            }
            if (!isShaded) {
                if (AWT_WINDOWING.containsMatchIn(ref)) {
                    val guarded = (ref == "java/awt/Desktop" && hasDesktopGuard) || (ref == "java/awt/Toolkit" && hasHeadlessGuard)
                    if (!guarded) {
                        c.awtClasses += className
                    }
                }
                if (ref.startsWith("org/lwjgl/sdl/")) {
                    if (c.sdl3Ref == null) c.sdl3Ref = className
                } else if (c.inputRef == null && INPUT_LIBS.any { ref.startsWith(it) }) {
                    c.inputRef = className
                }
                if (c.desktopFrameworkRef == null && DESKTOP_FRAMEWORKS.any { ref.startsWith(it) }) {
                    c.desktopFrameworkRef = className
                } else if (c.desktopFrameworkRef == null && !hasOsGuard && OS_DESKTOP_APIS.any { ref.startsWith(it) }) {
                    c.desktopFrameworkRef = className
                }
            }
        }
        if (info.mixinTargets.any(::isRenderTarget)) c.renderTouching += dottedName
        if (top) c.recordLauncherEdges(className, info.classRefs)
    }

    private fun readUpTo(input: InputStream, max: Int, c: Collector): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, BUF))
        val buf = ByteArray(BUF)
        var total = 0
        while (total < max) {
            c.checkTime()
            val n = input.read(buf, 0, minOf(buf.size, max - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun readText(input: InputStream, c: Collector, max: Int = MAX_TEXT): String? {
        val limit = minOf(max.toLong(), MAX_KEPT_TEXT - c.keptText).toInt()
        if (limit <= 0) return null
        val bytes = readUpTo(input, limit + 1, c)
        if (bytes.size > limit) return null
        c.keptText += bytes.size
        return bytes.toString(Charsets.UTF_8)
    }

    private class Deadline : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class NonClosing(input: InputStream) : FilterInputStream(input) {
        override fun close() {}
    }

    /** Checks the budget on every raw read, so skipping a huge entry inside ZipInputStream stays bounded. */
    private class Budgeted(
        input: InputStream,
        private val c: Collector,
        private val countInflated: Boolean = false,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            c.checkTime()
            val b = super.read()
            if (countInflated && b >= 0) c.inflated(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            c.checkTime()
            val n = super.read(b, off, len)
            if (countInflated && n > 0) c.inflated(n)
            return n
        }
    }

    /** ZipInputStream skips unread entry data through read(), so this also counts what closeEntry() inflates. */
    private class BudgetedZip(input: InputStream, private val c: Collector) : ZipInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            c.checkTime()
            val n = super.read(b, off, len)
            if (n > 0) c.inflated(n)
            return n
        }
    }

    private inner class Collector(
        private val deadline: Long,
        val mode: Mode,
        private val job: Job?,
        private val maxInflated: Long,
    ) {
        var partial = false
        var damaged = false
        var keptText = 0L
        private var inflatedBytes = 0L
        var notAZip = false
        var entries = 0
        var nestedDepth = 0
        var classCount = 0
        var unreadable = 0
        var maxTop: ClassVersionHit? = null
        var maxNested: ClassVersionHit? = null
        val glVersions = LinkedHashMap<String, String>()
        var hasGlCapabilities = false
        var openGlRef: String? = null
        val awtClasses = LinkedHashSet<String>()
        var inputRef: String? = null
        var sdl3Ref: String? = null
        var desktopFrameworkRef: String? = null
        var oldJnaVersion: String? = null
        val natives = mutableListOf<NativeLib>()
        val jsonFiles = LinkedHashMap<String, String>()
        val renderTouching = LinkedHashSet<String>()
        val packages = LinkedHashSet<String>()
        val topDescriptors = mutableListOf<ModDescriptor>()
        val nestedIds = LinkedHashSet<String>()
        val nestedVersions = LinkedHashMap<String, String?>()
        val nestedJava = mutableListOf<NestedJavaNeed>()
        val declaredMixins = LinkedHashSet<String>()
        var topManifest: Map<String, String> = emptyMap()
        private val tomls = ArrayDeque<Triple<Int, Boolean, String>>()
        private var manifestByDepth = HashMap<Int, Map<String, String>>()

        private var launcherPkg: String? = null
        private val launcherEdges = HashMap<String, List<String>>()
        private val usedFromGame = HashSet<String>()
        private var edgeCount = 0
        private var edgesOverflow = false

        fun damage() {
            damaged = true
            partial = true
        }

        /**
         * Edges between classes under the Main-Class package, and which of those classes the rest of
         * the jar uses, so desktop-only code reached only from Main-Class can be told apart.
         */
        fun recordLauncherEdges(className: String, refs: List<String>) {
            val pkg = launcherPkg ?: return
            val prefix = "$pkg/"
            val inner = refs.filter { it.startsWith(prefix) && it != className }
            if (inner.isEmpty() && !className.startsWith(prefix)) return
            edgeCount += inner.size
            if (edgeCount > MAX_LAUNCHER_EDGES) edgesOverflow = true
            if (edgesOverflow) return
            if (className.startsWith(prefix)) launcherEdges[className] = inner else usedFromGame += inner
        }

        private fun reach(roots: Collection<String>): Set<String> {
            val seen = HashSet<String>()
            val queue = ArrayDeque(roots)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                if (seen.add(n)) launcherEdges[n]?.let { queue.addAll(it) }
            }
            return seen
        }

        fun checkTime() {
            job?.ensureActive()
            if (clock.nanoTime() > deadline) throw Deadline()
        }

        fun inflated(n: Int) {
            inflatedBytes += n
            if (inflatedBytes > maxInflated) throw Deadline()
        }

        var modernSeen = false
        private val legacyDeps = LinkedHashMap<String, DeclaredDependency>()

        fun legacy(utf8: List<String>) {
            for (d in Descriptors.legacyDependencies(utf8)) legacyDeps.putIfAbsent(d.modId, d)
        }

        fun addDescriptor(d: ModDescriptor, top: Boolean) {
            declaredMixins += d.mixinConfigs.map(::normalizeEntryName)
            if (top) {
                if (d.format != DescriptorFormat.LEGACY_FORGE) modernSeen = true
                topDescriptors += d
            } else {
                d.modId?.let { id ->
                    nestedIds += id
                    nestedVersions.putIfAbsent(id.lowercase(), d.version)
                }
                for (p in d.provides) {
                    nestedIds += p
                    nestedVersions.putIfAbsent(p.lowercase(), d.version)
                }
                d.dependencies.filter { it.modId == "java" && it.kind == DepKind.REQUIRED }.forEach { nestedJava += NestedJavaNeed(d.loaders(), it) }
            }
        }

        fun addManifest(m: Map<String, String>, top: Boolean) {
            manifestByDepth[nestedDepth] = m
            if (top) {
                topManifest = m
                launcherPkg = mainClass(m)?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }
            }
            m["MixinConfigs"]?.split(',')?.map { normalizeEntryName(it.trim()) }?.filter { it.isNotEmpty() }?.let { declaredMixins += it }
        }

        // mods.toml can come before MANIFEST.MF in the zip, and ${file.jarVersion} needs the manifest.
        fun pendingToml(neoforge: Boolean, text: String) {
            if (nestedDepth == 0) modernSeen = true
            tomls.addLast(Triple(nestedDepth, neoforge, text))
        }

        fun flushToml(top: Boolean) {
            val mine = tomls.filter { it.first == nestedDepth }
            tomls.removeAll { it.first == nestedDepth }
            val implVersion = manifestByDepth.remove(nestedDepth)?.get("Implementation-Version")
            for ((_, neo, text) in mine) {
                Descriptors.modsToml(text, neo, implVersion)?.let { addDescriptor(it, top) }
            }
        }

        fun clearDepth(depth: Int) {
            tomls.removeAll { it.first == depth }
            manifestByDepth.remove(depth)
        }

        fun checkJnaPom(text: String) {
            val ver = text.lineSequence()
                .firstOrNull { it.startsWith("version=") }
                ?.substringAfter('=')
                ?.trim()
                ?: return
            val major = LooseVersion.parse(ver)?.nums?.firstOrNull() ?: return
            if (major < 5 && oldJnaVersion == null) oldJnaVersion = ver
        }

        fun result(size: Long, sha1: String?): JarFacts {
            if (partial) {
                while (tomls.isNotEmpty()) {
                    val (depth, neo, text) = tomls.removeFirst()
                    Descriptors.modsToml(text, neo, null)?.let { addDescriptor(it, depth == 0) }
                }
            }
            // Mods often ship a Main-Class that opens a Swing "put me in the mods folder" window; it never runs in game.
            val mainPkg = mainClass(topManifest)?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }
            val launcherOnly: (String) -> Boolean = if (mainPkg == null) {
                { false }
            } else if (edgesOverflow || launcherPkg == null) {
                { it.substringBeforeLast('/', "") == mainPkg }
            } else {
                val fromGame = reach(usedFromGame)
                val fromMain = reach(listOfNotNull(mainClass(topManifest)));
                { it !in fromGame && (it in fromMain || it.substringBeforeLast('/', "") == mainPkg) }
            }
            val awtRef = awtClasses.firstOrNull { !launcherOnly(it) }
            val configs = declaredMixins.mapNotNull { n -> jsonFiles[n]?.let { Descriptors.mixinConfig(n, it) } }
            val effectiveGlVersions = if (hasGlCapabilities) {
                glVersions.filterKeys { !it.startsWith("4.") }
            } else {
                glVersions.toMap()
            }
            return JarFacts(
                sizeBytes = size,
                sha1 = sha1,
                descriptors = topDescriptors.map {
                    if (it.format == DescriptorFormat.LEGACY_FORGE && legacyDeps.isNotEmpty()) it.copy(dependencies = it.dependencies + legacyDeps.values) else it
                },
                nestedModIds = nestedIds.toSet(),
                nestedModVersions = nestedVersions.toMap(),
                nestedJava = nestedJava.toList(),
                manifest = topManifest,
                classCount = classCount,
                unreadableClasses = unreadable,
                maxClassVersion = maxTop,
                maxNestedClassVersion = maxNested,
                glVersions = effectiveGlVersions,
                openGlRef = openGlRef,
                awtRef = awtRef,
                inputLibRef = inputRef,
                natives = natives.toList(),
                mixinConfigs = configs,
                declaredMixinConfigs = declaredMixins.toList(),
                renderTouchingClasses = renderTouching.toSet(),
                packages = packages.toSet(),
                partial = partial,
                notAZip = notAZip,
                damaged = damaged,
                textBytesKept = keptText,
                sdl3Ref = sdl3Ref,
                desktopFrameworkRef = desktopFrameworkRef,
                oldJnaVersion = oldJnaVersion,
            )
        }
    }

    companion object {
        /** Bump when a scanner change can give an installed jar a different verdict; saved verdicts are then checked again. */
        const val REVISION = 2
        const val DEFAULT_BUDGET_NANOS = 5_000_000_000L
        const val MAX_DEPTH = 3
        private const val ICON_BUDGET_NANOS = 2_000_000_000L
        private const val MAX_ICON_BYTES = 2 * 1024 * 1024
        private val ICON_DESCRIPTORS: List<Pair<String, (String) -> ModDescriptor?>> = listOf(
            "fabric.mod.json" to Descriptors::fabric,
            "quilt.mod.json" to Descriptors::quilt,
            "META-INF/neoforge.mods.toml" to { Descriptors.modsToml(it, true, null) },
            "META-INF/mods.toml" to { Descriptors.modsToml(it, false, null) },
            "mcmod.info" to Descriptors::legacyForge,
        )
        private val REQUIRED_MARKER = "required".toByteArray(Charsets.US_ASCII)
        private const val BUF = 64 * 1024
        private const val ELF_INSPECT_BYTES = 64 * 1024
        private const val ELF_MAX_SCAN_BYTES = 16 * 1024 * 1024
        private const val MAX_CLASS = 8 * 1024 * 1024
        private const val MAX_TEXT = 1024 * 1024
        private const val MAX_JSON = 256 * 1024
        private const val MAX_KEPT_TEXT = 4L * 1024 * 1024
        private const val MAX_INFLATED_BYTES = 512L * 1024 * 1024
        private const val MAX_LAUNCHER_EDGES = 20_000
        private fun mainClass(manifest: Map<String, String>): String? =
            manifest["Main-Class"]?.trim()?.replace('.', '/')?.takeIf { it.isNotEmpty() }
        private const val JARJAR_METADATA = "META-INF/jarjar/metadata.json"
        private const val OPTIFINE_TWEAKER = "optifine/OptiFineTweaker.class"
        private const val JNA_POM_PROPERTIES = "META-INF/maven/net.java.dev.jna/jna/pom.properties"
        private val META_FILES = setOf("fabric.mod.json", "quilt.mod.json", "META-INF/mods.toml", "META-INF/neoforge.mods.toml", "mcmod.info", JARJAR_METADATA)
        private val SO_FILE = Regex("""\.so(?:\.\d+)*$""")
        private val GLIBC_MARKERS = listOf(
            "ld-linux-aarch64.so.1",
            "ld-linux-armhf.so.3",
            "libc.so.6",
            "libstdc++.so.6",
            "libm.so.6",
            "libpthread.so.0",
            "libdl.so.2",
            "libX11.so",
            "libGL.so.1",
            "GLIBC_2.",
        ).map { it.toByteArray(Charsets.US_ASCII) }
        private val BIONIC_MARKERS = listOf("libandroid.so", "liblog.so").map { it.toByteArray(Charsets.US_ASCII) }
        private val SHADED_PACKAGES = listOf("org/apache/", "com/google/", "org/slf4j/", "io/netty/", "kotlin/", "com/sun/jna/")
        private val AWT_WINDOWING = Regex("""^(?:javax/swing/|javafx/|org/lwjgl/system/jawt/|org/lwjgl/util/(?:nfd|tinyfd)/|java/awt/(?:Frame|Dialog|Window|Canvas|Component|Container|Panel|Toolkit|SystemTray|TrayIcon|Robot|FileDialog|SplashScreen|PopupMenu|MenuBar|AWTEvent|Desktop)(?:\$.*)?$)""")
        private val GL_CLASS = Regex("""org/lwjgl/opengl/GL([1-4])([0-9])C?""")
        private val INPUT_LIBS = listOf(
            "net/java/games/input/",
            "io/github/libsdl4j/",
            "com/studiohartman/jamepad/",
            "org/libsdl/",
        )
        private val DESKTOP_FRAMEWORKS = listOf(
            "org/cef/",
            "net/montoyo/mcef/",
            "uk/co/caprica/vlcj/",
            "org/lwjgl/openvr/",
            "org/lwjgl/openxr/",
            "org/lwjgl/opencl/",
            "org/jocl/",
            "jcuda/",
            "com/codedisaster/steamworks/",
            "club/minnced/discord/rpc/",
            "com/jagrosh/discordipc/",
            "de/jcm/discordgamesdk/",
            "net/arikia/dev/drpc/",
        )
        private val OS_DESKTOP_APIS = listOf(
            "java/lang/foreign/",
            "org/lwjgl/opengl/WGL",
            "org/lwjgl/opengl/GLX",
            "org/lwjgl/opengl/CGL",
        )
        private val RENDER_PACKAGES = listOf("com/mojang/blaze3d/", "com/mojang/renderpearl/")

        /** The core renderer classes, by Mojang name and by Fabric Intermediary name. */
        private val RENDER_CLASSES = setOf(
            "net/minecraft/client/renderer/LevelRenderer",
            "net/minecraft/client/renderer/GameRenderer",
            "net/minecraft/client/renderer/chunk/SectionRenderDispatcher",
            "net/minecraft/client/renderer/chunk/ChunkRenderDispatcher",
            "net/minecraft/class_761",
            "net/minecraft/class_757",
            "net/minecraft/class_846",
        )

        internal fun isRenderTarget(name: String): Boolean =
            RENDER_PACKAGES.any { name.startsWith(it) } || name.substringBefore('$') in RENDER_CLASSES
    }
}

private fun ByteArray.containsAscii(needle: ByteArray, limit: Int = size): Boolean {
    if (needle.isEmpty() || limit < needle.size) return false
    val first = needle[0]
    var i = 0
    val last = limit - needle.size
    while (i <= last) {
        if (this[i] == first) {
            var j = 1
            while (j < needle.size && this[i + j] == needle[j]) j++
            if (j == needle.size) return true
        }
        i++
    }
    return false
}
