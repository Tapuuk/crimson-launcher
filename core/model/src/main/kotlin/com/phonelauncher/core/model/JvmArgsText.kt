package com.phonelauncher.core.model

/** Java arguments typed as one line, split and joined like a shell: quotes group words and are stripped. */
object JvmArgsText {
    /**
     * Whitespace separates arguments outside quotes. Single quotes keep everything literally; double quotes
     * and bare text take a backslash as an escape for the next character. An unclosed quote runs to the end.
     */
    fun split(text: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inArg = false
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quote == '\'' -> if (c == '\'') quote = null else cur.append(c)
                c == '\\' && i + 1 < text.length && (quote == null || text[i + 1] == '"' || text[i + 1] == '\\') -> {
                    cur.append(text[++i]); inArg = true
                }
                quote == '"' -> if (c == '"') quote = null else cur.append(c)
                c == '"' || c == '\'' -> { quote = c; inArg = true }
                c.isWhitespace() -> if (inArg) { out += cur.toString(); cur.clear(); inArg = false }
                else -> { cur.append(c); inArg = true }
            }
            i++
        }
        if (inArg) out += cur.toString()
        return out
    }

    /** The inverse of [split]: `split(join(args)) == args` for any list. */
    fun join(args: List<String>): String = args.joinToString(" ") { quote(it) }

    private fun quote(arg: String): String =
        if (arg.isNotEmpty() && arg.none { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }) arg
        else "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
