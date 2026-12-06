package com.phonelauncher.engine.exit

import java.io.File
import java.io.InputStream
import java.util.BitSet
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Removes the account's access token, uuid, xuid and player name from files in a session folder, which the
 * user can share. Values too short to be told apart from ordinary text (an offline token of "0", a one-letter
 * name) are left alone.
 */
class SessionScrubber(private val secrets: Map<String, String>) {
    private val usable = secrets.filterKeys { it.length >= MIN_SECRET_LENGTH }
    private val patterns: List<Pair<Regex, String>> = usable.entries
        .sortedByDescending { it.key.length }
        .map { (value, label) -> Regex("(?<![A-Za-z0-9_])" + Regex.escape(value) + "(?![A-Za-z0-9_])") to label }

    /**
     * Every [FRAGMENT_LENGTH]-character piece of the long secrets. A log line split across two reads can lose its
     * start (pojavexec drops any read holding "Session ID is"), leaving only the token's tail in the file.
     */
    private val fragments: Map<String, String> = buildMap {
        for ((value, label) in usable) {
            if (value.length < MIN_FRAGMENT_SECRET_LENGTH) continue
            for (i in 0..value.length - FRAGMENT_LENGTH) putIfAbsent(value.substring(i, i + FRAGMENT_LENGTH), label)
        }
    }

    private val textNeedles = Needles(usable.keys, fragments.keys)

    /**
     * Raw binary data is searched for the token, uuid and xuid only. Random bytes match a short player name like
     * "Max" often enough that frame data would be lost in a few percent of long sessions.
     */
    private val binaryNeedles = Needles(usable.filterValues { it != PLAYER_LABEL }.keys, fragments.keys)

    fun scrub(text: String): String {
        val m = ACCESS_TOKEN_ARG.matcher(text)
        val sb = StringBuilder(text.length)
        var last = 0
        while (m.find()) {
            val value = m.group(2)
            if (value.startsWith("\${") || value == "0") continue
            sb.append(text, last, m.start(2)).append(TOKEN_LABEL)
            last = m.end()
        }
        var out = if (last == 0) text else sb.append(text, last, text.length).toString()
        out = SESSION_ID.matcher(out).replaceAll("$1$TOKEN_LABEL")
        out = JWT.matcher(out).replaceAll(TOKEN_LABEL)
        for ((regex, label) in patterns) out = regex.replace(out, Regex.escapeReplacement(label))
        return scrubFragments(out)
    }

    /** Replaces each run of token characters that overlaps a fragment of a long secret, from the first fragment hit to the last. */
    private fun scrubFragments(text: String): String {
        if (fragments.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var last = 0
        val run = SECRET_CHARS.matcher(text)
        while (run.find()) {
            if (run.end() - run.start() < FRAGMENT_LENGTH) continue
            var start = -1
            var end = -1
            var label: String? = null
            for (i in run.start()..run.end() - FRAGMENT_LENGTH) {
                val hit = fragments[text.substring(i, i + FRAGMENT_LENGTH)] ?: continue
                if (start < 0) start = i
                end = i + FRAGMENT_LENGTH
                label = hit
            }
            if (start < 0) continue
            sb.append(text, last, start).append(label)
            last = end
        }
        if (last == 0) return text
        return sb.append(text, last, text.length).toString()
    }

    /** Copies [src] to [dst] with secrets removed. A file that can't be scrubbed as text is copied only when it holds no secret. */
    fun copy(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (!scrubbableAsText(src)) {
            if (!holdsSecret(src)) src.copyTo(dst, overwrite = true)
            return
        }
        dst.writeText(scrub(src.readText(Charsets.UTF_8)))
    }

    /**
     * Rewrites every text file under [dir] that holds a secret, and deletes any other file that does (binary,
     * compressed, or too big to rewrite) or that can't be read. Returns how many files changed or were deleted.
     */
    fun scrubDir(dir: File): Int {
        var changed = 0
        dir.walkTopDown().filter { it.isFile && it.length() > 0 && it.name !in OWN_FORMATS }.forEach { f ->
            runCatching {
                if (!scrubbableAsText(f)) {
                    if (holdsSecret(f) && f.delete()) changed++
                    return@runCatching
                }
                val text = f.readText(Charsets.UTF_8)
                val clean = scrub(text)
                if (clean != text) {
                    val tmp = File(f.parentFile, ".${f.name}.scrub")
                    tmp.writeText(clean)
                    if (!tmp.renameTo(f)) {
                        f.writeText(clean)
                        tmp.delete()
                    }
                    changed++
                }
            }.onFailure { if (f.delete()) changed++ }
        }
        return changed
    }

    /** Whether a shared copy of [f] is its text, cleaned. */
    fun sharesAsText(f: File): Boolean = f.name !in OWN_FORMATS && scrubbableAsText(f)

    /** Whether a file that isn't shared as text may go out as it is. */
    fun sharesAsIs(f: File): Boolean = f.name in OWN_FORMATS || !holdsSecret(f)

    private fun scrubbableAsText(f: File): Boolean {
        if (f.length() > MAX_TEXT_BYTES || f.extension.lowercase() in COMPRESSED) return false
        val head = f.inputStream().use { input -> ByteArray(minOf(f.length(), 8192L).toInt()).also { input.read(it) } }
        return head.none { it == 0.toByte() }
    }

    /**
     * Whether the file holds a secret, or a [FRAGMENT_LENGTH]-character piece of the token or uuid, in UTF-8 or
     * UTF-16. The contents of a gzip or zip file are searched like text.
     */
    fun holdsSecret(f: File): Boolean {
        val binary = f.extension.lowercase() in COMPRESSED ||
            f.inputStream().use { input -> ByteArray(minOf(f.length(), 8192L).toInt()).also { input.read(it) } }.any { it == 0.toByte() }
        if (f.inputStream().use { (if (binary) binaryNeedles else textNeedles).foundIn(it) }) return true
        return when (f.extension.lowercase()) {
            "gz" -> runCatching { GZIPInputStream(f.inputStream()).use(textNeedles::foundIn) }.getOrDefault(true)
            "zip", "jar" -> runCatching {
                ZipInputStream(f.inputStream()).use { zip ->
                    generateSequence { zip.nextEntry }.any { textNeedles.foundIn(zip) }
                }
            }.getOrDefault(true)
            else -> false
        }
    }

    /** Byte patterns of whole secrets and of secret pieces, each in UTF-8, UTF-16LE and UTF-16BE. */
    private class Needles(whole: Collection<String>, pieces: Collection<String>) {
        private val wholes = encodings(whole)
        private val windows = encodings(pieces).groupBy { it.size }.map { (size, p) -> Window(size, p) }
        private val overlap = maxOf(wholes.maxOfOrNull { it.size } ?: 1, windows.maxOfOrNull { it.size } ?: 1) - 1

        fun foundIn(input: InputStream): Boolean {
            if (wholes.isEmpty() && windows.isEmpty()) return false
            val buf = ByteArray(1 shl 20)
            var kept = 0
            while (true) {
                val n = input.read(buf, kept, buf.size - kept)
                if (n <= 0) return false
                val len = kept + n
                if (wholes.any { indexOf(buf, len, it) >= 0 } || windows.any { it.foundIn(buf, len) }) return true
                kept = minOf(overlap, len)
                System.arraycopy(buf, len - kept, buf, 0, kept)
            }
        }

        private fun encodings(values: Collection<String>): List<ByteArray> =
            values.flatMap { v -> listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).map { v.toByteArray(it) } }

        private fun indexOf(hay: ByteArray, len: Int, needle: ByteArray): Int {
            outer@ for (i in 0..len - needle.size) {
                for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }
    }

    /** Finds any of many same-length patterns with a rolling hash, one table lookup per byte. */
    private class Window(val size: Int, patterns: List<ByteArray>) {
        private val sorted = patterns.distinctBy { it.toList() }.sortedBy { hash(it, 0) }
        private val hashes = LongArray(sorted.size) { hash(sorted[it], 0) }
        private val top = (1 until size).fold(1L) { acc, _ -> acc * BASE }
        private val filter = BitSet(FILTER_BITS).apply { hashes.forEach { set((it and FILTER_MASK).toInt()) } }

        fun foundIn(buf: ByteArray, len: Int): Boolean {
            if (len < size) return false
            var h = hash(buf, 0)
            var i = 0
            while (true) {
                if (hit(h, buf, i)) return true
                if (i + size >= len) return false
                h = (h - (buf[i].toLong() and 0xff) * top) * BASE + (buf[i + size].toLong() and 0xff)
                i++
            }
        }

        private fun hit(h: Long, buf: ByteArray, at: Int): Boolean {
            if (!filter[(h and FILTER_MASK).toInt()]) return false
            var k = hashes.binarySearch(h)
            if (k < 0) return false
            while (k > 0 && hashes[k - 1] == h) k--
            while (k < hashes.size && hashes[k] == h) {
                val p = sorted[k++]
                if (p.indices.all { buf[at + it] == p[it] }) return true
            }
            return false
        }

        private fun hash(b: ByteArray, from: Int): Long {
            var h = 0L
            for (i in from until from + size) h = h * BASE + (b[i].toLong() and 0xff)
            return h
        }

        private companion object {
            const val BASE = 1_000_003L
            const val FILTER_BITS = 1 shl 20
            const val FILTER_MASK = FILTER_BITS - 1L
        }
    }

    companion object {
        const val TOKEN_LABEL = "<access token>"
        private const val PLAYER_LABEL = "<player>"
        private const val MIN_SECRET_LENGTH = 3
        private const val MIN_FRAGMENT_SECRET_LENGTH = 24
        private const val FRAGMENT_LENGTH = 12
        private const val MAX_TEXT_BYTES = 64L * 1024 * 1024
        private val COMPRESSED = setOf("gz", "zip", "jar")

        /** The launcher's own binary formats, which never hold account values. */
        private val OWN_FORMATS = setOf("frames.bin", "frames.ring")
        // Plain java.util.regex matchers: Kotlin's findAll and replace with a transform start a new Matcher per
        // match, and on Android 8 each one copies the whole text into native memory, gigabytes for one hs_err.
        private val SECRET_CHARS = Pattern.compile("[A-Za-z0-9._\\-]+")
        /** Old versions (1.7.10, 1.8.9) log `Session ID is token:<jwt>:<uuid>`, including tokens that aren't this phone's. */
        private val SESSION_ID = Pattern.compile("(Session ID is token:)[^:\\s)]+")
        private val JWT = Pattern.compile("eyJ[\\w-]{10,}\\.[\\w-]+\\.[\\w-]+")
        private val ACCESS_TOKEN_ARG = Pattern.compile("""(--accessToken[\s,"'=\]]+)([^\s,"'\]]+)""")

        /**
         * The secrets of one launch, read from its arguments: `--username`, `--uuid` (with and without dashes),
         * `--xuid`, the old-version skin fix's `-Dpl.legacySkins.player=` and `.uuid=`, and the token the game
         * process received separately.
         */
        fun forLaunch(argv: List<String>, accessToken: String?): SessionScrubber {
            fun after(flag: String) = argv.indexOf(flag).takeIf { it >= 0 && it + 1 < argv.size }?.let { argv[it + 1] }
            fun property(name: String) = argv.firstOrNull { it.startsWith("-D$name=") }?.substringAfter('=')
            val secrets = LinkedHashMap<String, String>()
            accessToken?.takeIf { it.length >= 8 }?.let { secrets[it] = TOKEN_LABEL }
            listOfNotNull(after("--uuid"), property("pl.legacySkins.uuid")).filter { it.length >= 32 }.forEach { uuid ->
                val plain = uuid.replace("-", "")
                secrets[plain] = "<uuid>"
                if (plain.length == 32) {
                    secrets["${plain.substring(0, 8)}-${plain.substring(8, 12)}-${plain.substring(12, 16)}-${plain.substring(16, 20)}-${plain.substring(20)}"] = "<uuid>"
                }
            }
            after("--xuid")?.takeIf { it != "0" && it.length >= 5 }?.let { secrets[it] = "<xuid>" }
            listOfNotNull(after("--username"), property("pl.legacySkins.player"))
                .filter { it.isNotEmpty() && !it.startsWith("\${") }
                .forEach { secrets[it] = PLAYER_LABEL }
            return SessionScrubber(secrets)
        }
    }
}
