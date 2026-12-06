package com.phonelauncher.compat.scan

internal class TomlException(message: String) : Exception(message)

/**
 * The subset of TOML that mods.toml files use: tables, arrays of tables, dotted and quoted keys,
 * basic/literal/multi-line strings, numbers, booleans, arrays and inline tables. Dates come back
 * as raw strings. Tables are maps, arrays of tables are lists of maps.
 */
internal class MiniToml private constructor(private val s: String) {
    private var pos = 0
    private var depth = 0
    private val root = LinkedHashMap<String, Any?>()

    companion object {
        private const val MAX_NESTING = 64

        fun parse(text: String): Map<String, Any?> = MiniToml(text.removePrefix("\uFEFF")).document()
    }

    private fun document(): Map<String, Any?> {
        var current: MutableMap<String, Any?> = root
        while (true) {
            skipBlank()
            if (eof()) break
            if (peek() == '[') {
                val array = s.startsWith("[[", pos)
                pos += if (array) 2 else 1
                val key = key()
                expect(']')
                if (array) expect(']')
                current = if (array) appendTable(key) else openTable(key)
            } else {
                val key = key()
                expect('=')
                val value = value()
                assign(current, key, value)
            }
            endOfLine()
        }
        return root
    }

    private fun openTable(path: List<String>): MutableMap<String, Any?> {
        var m: MutableMap<String, Any?> = root
        for (k in path) m = child(m, k)
        return m
    }

    private fun appendTable(path: List<String>): MutableMap<String, Any?> {
        var m: MutableMap<String, Any?> = root
        for (k in path.dropLast(1)) m = child(m, k)
        val last = path.last()
        @Suppress("UNCHECKED_CAST")
        val list = when (val existing = m[last]) {
            null -> mutableListOf<Any?>().also { m[last] = it }
            is MutableList<*> -> existing as MutableList<Any?>
            else -> throw TomlException("'$last' is not an array of tables")
        }
        return LinkedHashMap<String, Any?>().also { list.add(it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun child(m: MutableMap<String, Any?>, k: String): MutableMap<String, Any?> =
        when (val existing = m[k]) {
            null -> LinkedHashMap<String, Any?>().also { m[k] = it }
            is MutableMap<*, *> -> existing as MutableMap<String, Any?>
            is MutableList<*> -> (existing.lastOrNull() as? MutableMap<String, Any?>)
                ?: throw TomlException("'$k' is not a table")
            else -> throw TomlException("'$k' is not a table")
        }

    private fun assign(target: MutableMap<String, Any?>, key: List<String>, value: Any?) {
        var m = target
        for (k in key.dropLast(1)) m = child(m, k)
        m[key.last()] = value
    }

    private fun key(): List<String> {
        val parts = mutableListOf<String>()
        while (true) {
            skipSpaces()
            parts += when (peek()) {
                '"' -> basicString()
                '\'' -> literalString()
                else -> {
                    val start = pos
                    while (!eof() && (peek().isLetterOrDigit() || peek() == '_' || peek() == '-')) pos++
                    if (start == pos) throw TomlException("bad key at $pos")
                    s.substring(start, pos)
                }
            }
            skipSpaces()
            if (!eof() && peek() == '.') pos++ else return parts
        }
    }

    private fun value(): Any? {
        skipSpaces()
        if (eof()) throw TomlException("missing value")
        return when {
            s.startsWith("\"\"\"", pos) -> multiBasic()
            s.startsWith("'''", pos) -> multiLiteral()
            peek() == '"' -> basicString()
            peek() == '\'' -> literalString()
            peek() == '[' -> nested { array() }
            peek() == '{' -> nested { inlineTable() }
            else -> scalar()
        }
    }

    private inline fun <T> nested(block: () -> T): T {
        if (++depth > MAX_NESTING) throw TomlException("nested deeper than $MAX_NESTING")
        try {
            return block()
        } finally {
            depth--
        }
    }

    private fun array(): List<Any?> {
        pos++
        val out = mutableListOf<Any?>()
        while (true) {
            skipBlank()
            if (eof()) throw TomlException("unterminated array")
            if (peek() == ']') { pos++; return out }
            out += value()
            skipBlank()
            if (!eof() && peek() == ',') pos++
        }
    }

    private fun inlineTable(): Map<String, Any?> {
        pos++
        val out = LinkedHashMap<String, Any?>()
        while (true) {
            skipSpaces()
            if (eof()) throw TomlException("unterminated inline table")
            if (peek() == '}') { pos++; return out }
            val k = key()
            expect('=')
            assign(out, k, value())
            skipSpaces()
            if (!eof() && peek() == ',') pos++
        }
    }

    private fun scalar(): Any? {
        val start = pos
        while (!eof() && peek() !in ",]}#\n\r") pos++
        val raw = s.substring(start, pos).trim()
        if (raw.isEmpty()) throw TomlException("empty value at $start")
        return when (raw) {
            "true" -> true
            "false" -> false
            else -> raw.replace("_", "").let { it.toLongOrNull() ?: it.toDoubleOrNull() } ?: raw
        }
    }

    private fun basicString(): String {
        pos++
        val sb = StringBuilder()
        while (true) {
            if (eof() || peek() == '\n') throw TomlException("unterminated string")
            val c = s[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> escape(sb)
                else -> sb.append(c)
            }
        }
    }

    private fun literalString(): String {
        pos++
        val end = s.indexOf('\'', pos)
        if (end < 0) throw TomlException("unterminated string")
        return s.substring(pos, end).also { pos = end + 1 }
    }

    private fun multiBasic(): String {
        pos += 3
        if (s.startsWith("\r\n", pos)) pos += 2 else if (s.startsWith("\n", pos)) pos++
        val sb = StringBuilder()
        while (true) {
            if (eof()) throw TomlException("unterminated string")
            if (s.startsWith("\"\"\"", pos)) {
                pos += 3
                while (!eof() && peek() == '"') { sb.append('"'); pos++ }
                return sb.toString()
            }
            val c = s[pos++]
            if (c == '\\') {
                if (!eof() && (peek() == '\n' || peek() == '\r' || peek() == ' ' || peek() == '\t')) {
                    while (!eof() && peek().isWhitespace()) pos++
                } else escape(sb)
            } else sb.append(c)
        }
    }

    private fun multiLiteral(): String {
        pos += 3
        if (s.startsWith("\r\n", pos)) pos += 2 else if (s.startsWith("\n", pos)) pos++
        val end = s.indexOf("'''", pos)
        if (end < 0) throw TomlException("unterminated string")
        return s.substring(pos, end).also { pos = end + 3 }
    }

    private fun escape(sb: StringBuilder) {
        if (eof()) throw TomlException("bad escape")
        when (val e = s[pos++]) {
            'n' -> sb.append('\n')
            't' -> sb.append('\t')
            'r' -> sb.append('\r')
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            '"' -> sb.append('"')
            '\\' -> sb.append('\\')
            'u', 'U' -> {
                val len = if (e == 'u') 4 else 8
                if (pos + len > s.length) throw TomlException("bad escape")
                val cp = s.substring(pos, pos + len).toLongOrNull(16) ?: throw TomlException("bad escape")
                if (cp > Character.MAX_CODE_POINT || cp in 0xD800L..0xDFFFL) throw TomlException("bad code point")
                sb.appendCodePoint(cp.toInt())
                pos += len
            }
            else -> throw TomlException("bad escape \\$e")
        }
    }

    private fun endOfLine() {
        skipSpaces()
        if (eof()) return
        when (peek()) {
            '#' -> while (!eof() && peek() != '\n') pos++
            '\n', '\r' -> {}
            else -> throw TomlException("unexpected '${peek()}' at $pos")
        }
    }

    private fun skipSpaces() {
        while (!eof() && (peek() == ' ' || peek() == '\t')) pos++
    }

    private fun skipBlank() {
        while (!eof()) {
            when (peek()) {
                ' ', '\t', '\n', '\r' -> pos++
                '#' -> while (!eof() && peek() != '\n') pos++
                else -> return
            }
        }
    }

    private fun expect(c: Char) {
        skipSpaces()
        if (eof() || peek() != c) throw TomlException("expected '$c' at $pos")
        pos++
    }

    private fun peek() = s[pos]
    private fun eof() = pos >= s.length
}
