package com.phonelauncher.app.ui.logs

import com.phonelauncher.engine.exit.SessionScrubber
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Takes out of a log what must not go public: everything [SessionScrubber] removes for the given [secrets]
 * (access token, session id, uuid, xuid, account id, player name), any value after a launch argument that
 * carries one, any JWT, Microsoft sign-in code or token, `Session ID is` line or Xbox Live header whichever account it belongs to, email
 * addresses, and the app's own folders and the user's storage path, which name the package and the Android
 * user. The player name stays only when [keepPlayerName] is set.
 */
class LogRedactor(secrets: Map<String, String>, packageName: String, private val keepPlayerName: Boolean) {
    private val scrubber = SessionScrubber(if (keepPlayerName) secrets.filterValues { it != PLAYER } else secrets)
    private val appData = Pattern.compile("/data/(?:user(?:_de)?/\\d+|data)/" + Pattern.quote(packageName) + "(?![\\w.-])")
    private val args = Pattern.compile(
        "(--(" + ARG_LABELS.keys.filter { keepPlayerName.not() || it != "username" }.joinToString("|") + ")[\\s,\"'=\\]]+)([^\\s,\"'\\]]+)",
    )

    fun redact(text: String): String {
        var out = appData.matcher(text).replaceAll(APP_DATA)
        out = STORAGE.matcher(out).replaceAll(STORAGE_LABEL)
        // The scrubber goes first: its patterns stop at a space, so they would cut into a placeholder put in before them.
        out = scrubber.scrub(out)
        out = replaceArgs(out)
        out = SESSION_ID.matcher(out).replaceAll("$1${SessionScrubber.TOKEN_LABEL}:<uuid>")
        out = XBL_HEADER.matcher(out).replaceAll("$1<uhs>;${SessionScrubber.TOKEN_LABEL}")
        out = JWT.matcher(out).replaceAll(SessionScrubber.TOKEN_LABEL)
        out = URL_PARAM.matcher(out).replaceAll("$1${SessionScrubber.TOKEN_LABEL}")
        out = JSON_TOKEN.matcher(out).replaceAll("$1${SessionScrubber.TOKEN_LABEL}")
        out = LIVE_TOKEN.matcher(out).replaceAll(SessionScrubber.TOKEN_LABEL)
        return EMAIL.matcher(out).replaceAll(EMAIL_LABEL)
    }

    private fun replaceArgs(text: String): String {
        val m: Matcher = args.matcher(text)
        val sb = StringBuilder(text.length)
        var last = 0
        while (m.find()) {
            val value = m.group(3)
            if (value.startsWith("\${") || value == "0" || value.startsWith("<")) continue
            sb.append(text, last, m.start(3)).append(ARG_LABELS.getValue(m.group(2)))
            last = m.end()
        }
        return if (last == 0) text else sb.append(text, last, text.length).toString()
    }

    companion object {
        const val PLAYER = "<player>"
        const val APP_DATA = "<app data>"
        const val STORAGE_LABEL = "<storage>"
        const val EMAIL_LABEL = "<email>"

        private val ARG_LABELS = mapOf(
            "accessToken" to SessionScrubber.TOKEN_LABEL,
            "uuid" to "<uuid>",
            "xuid" to "<xuid>",
            "clientId" to "<client id>",
            "session" to SessionScrubber.TOKEN_LABEL,
            "username" to PLAYER,
        )

        /** Old versions log `Session ID is token:<token>:<uuid>`, for whichever account launched them. */
        private val SESSION_ID = Pattern.compile("(Session ID is token:)(?:<access token>|[^:\\s)]+):[^\\s)]+")

        /** An Xbox Live `Authorization` value, `XBL3.0 x=<user hash>;<XSTS token>`. */
        private val XBL_HEADER = Pattern.compile("(XBL3\\.0 x=)[^;\\s]+;(?:<access token>|[^\\s\"',]+)")

        private val JWT = Pattern.compile("eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+")

        /** The code or token in a sign-in redirect, `?code=M.C507...`. */
        private val URL_PARAM = Pattern.compile("([?&](?:code|access_token|refresh_token|id_token)=)[^&\\s\"']+")

        /** The tokens in a token answer, `"refresh_token":"M.R3..."`. */
        private val JSON_TOKEN = Pattern.compile("(\"(?:access_token|refresh_token|id_token)\"\\s*:\\s*\")[^\"]+")

        /** The codes and tokens of Microsoft's public client: `M.C507_BAY.2.U.…` and `EwB…`. */
        private val LIVE_TOKEN = Pattern.compile("\\bM\\.[A-Z]\\d+_[A-Z]{2,3}\\.[\\w.!*$-]{20,}|\\bEw[A-D][\\w+/=-]{100,}")

        private val STORAGE = Pattern.compile("/(?:storage/emulated/\\d+|storage/self/primary|sdcard)(?![\\w.-])")
        private val EMAIL = Pattern.compile("(?<![\\w.+-])[\\w.+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}(?![\\w-])")
    }
}
