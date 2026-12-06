package com.phonelauncher.core.model

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Mojang's log configs write each console event as `<log4j:Event>` XML. These turn that back into the
 * `[HH:mm:ss] [thread/LEVEL]: message` lines of the game's file log. Lines outside events pass through.
 */
object GameLogText {
    private const val OPEN = "<log4j:Event"
    private const val CLOSE = "</log4j:Event>"
    private const val CDATA_OPEN = "<![CDATA["
    private const val CDATA_CLOSE = "]]>"

    /** An event this long without its closing tag is a cut-off one; it is printed as far as it goes. */
    private const val MAX_EVENT_CHARS = 1024 * 1024

    private val ATTR = Regex("""(\w+)="([^"]*)"""")
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun hasEvents(text: String): Boolean = OPEN in text

    fun plain(text: String, zone: ZoneId = ZoneId.systemDefault()): String {
        if (!hasEvents(text)) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val start = text.indexOf(OPEN, i)
            if (start < 0) {
                out.append(text, i, text.length)
                break
            }
            out.append(text, i, indentStart(text, i, start))
            val tagEnd = text.indexOf('>', start)
            val nextOpen = text.indexOf(OPEN, start + OPEN.length).let { if (it < 0) text.length else it }
            val close = text.indexOf(CLOSE, start).let { if (it < 0 || it > nextOpen) -1 else it }
            val end = if (close >= 0) close else nextOpen
            if (tagEnd < 0 || tagEnd > end) {
                out.append(text, start, end)
                i = end
                continue
            }
            render(text.substring(start + OPEN.length, tagEnd), text.substring(tagEnd + 1, end), zone, out)
            i = if (close >= 0) skipNewline(text, close + CLOSE.length) else end
        }
        return out.toString()
    }

    /** Streams [lines], buffering only one event at a time. */
    fun plainLines(lines: Sequence<String>, zone: ZoneId = ZoneId.systemDefault()): Sequence<String> = sequence {
        val event = StringBuilder()
        suspend fun SequenceScope<String>.flush() {
            if (event.isEmpty()) return
            yieldAll(plain(event.toString(), zone).removeSuffix("\n").lines())
            event.setLength(0)
        }
        for (line in lines) {
            if (event.isEmpty() && OPEN !in line) {
                yield(line)
                continue
            }
            event.append(line).append('\n')
            if (CLOSE in line && event.lastIndexOf(OPEN) < event.lastIndexOf(CLOSE) || event.length > MAX_EVENT_CHARS) flush()
        }
        flush()
    }

    /** Rewrites [file] as plain text when it holds log events. Returns whether it changed. */
    fun rewrite(file: File, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!file.isFile || !file.bufferedReader().use { r -> r.lineSequence().any { OPEN in it } }) return false
        val tmp = File(file.parentFile, ".${file.name}.plain")
        file.bufferedReader().use { r ->
            tmp.bufferedWriter().use { w -> plainLines(r.lineSequence(), zone).forEach { w.write(it); w.write("\n") } }
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return true
    }

    private fun render(attrs: String, body: String, zone: ZoneId, out: StringBuilder) {
        val a = ATTR.findAll(attrs).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
        val time = a["timestamp"]?.toLongOrNull()?.let { TIME.format(Instant.ofEpochMilli(it).atZone(zone)) }
        out.append('[').append(time ?: "??:??:??").append("] [").append(a["thread"].orEmpty())
            .append('/').append(a["level"].orEmpty()).append("]: ")
        out.append(element(body, "log4j:Message").orEmpty()).append('\n')
        element(body, "log4j:Throwable")?.trimEnd('\n', '\r')?.takeIf { it.isNotEmpty() }?.let { out.append(it).append('\n') }
    }

    private fun element(body: String, name: String): String? {
        val open = body.indexOf("<$name>").takeIf { it >= 0 } ?: return null
        val from = open + name.length + 2
        val close = body.indexOf("</$name>", from)
        return if (close >= 0) content(body.substring(from, close)) else content(body.substring(from)).trimEnd()
    }

    private fun content(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cdata = raw.indexOf(CDATA_OPEN, i)
            if (cdata < 0) {
                out.append(unescape(raw.substring(i)))
                break
            }
            out.append(unescape(raw.substring(i, cdata)))
            val from = cdata + CDATA_OPEN.length
            val end = raw.indexOf(CDATA_CLOSE, from).let { if (it < 0) raw.length else it }
            out.append(raw, from, end)
            i = minOf(raw.length, end + CDATA_CLOSE.length)
        }
        return out.toString()
    }

    private val ENTITY = Regex("&(lt|gt|amp|quot|apos|#\\d{1,7}|#x[0-9a-fA-F]{1,6});")

    private fun unescape(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "lt" -> "<"
            "gt" -> ">"
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }

    /** Where the indentation before an event tag starts, so it isn't copied as a blank prefix. */
    private fun indentStart(text: String, from: Int, tag: Int): Int {
        var j = tag
        while (j > from && (text[j - 1] == ' ' || text[j - 1] == '\t')) j--
        return if (j == from || text[j - 1] == '\n') j else tag
    }

    private fun skipNewline(text: String, at: Int): Int = when {
        text.startsWith("\r\n", at) -> at + 2
        text.startsWith("\n", at) -> at + 1
        else -> at
    }
}
