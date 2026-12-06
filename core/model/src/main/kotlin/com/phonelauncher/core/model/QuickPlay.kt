package com.phonelauncher.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where the game goes straight after it starts, instead of the title screen. */
@Serializable
sealed interface QuickPlay {
    /** [folder] is the world's folder name under saves/, not its display name. */
    @Serializable @SerialName("world")
    data class World(val folder: String) : QuickPlay

    /** [address] is what the user typed, `host` or `host:port`. */
    @Serializable @SerialName("server")
    data class Server(val address: String) : QuickPlay
}

/** A Minecraft server address: `host`, `host:port`, `[v6]` or `[v6]:port`. */
data class ServerAddress(val host: String, val port: Int) {
    override fun toString(): String =
        (if (':' in host) "[$host]" else host) + if (port == DEFAULT_PORT) "" else ":$port"

    companion object {
        const val DEFAULT_PORT = 25565
        private val HOST = Regex("""[A-Za-z0-9._\-]+""")
        private val V6 = Regex("""[0-9A-Fa-f:.]+""")

        fun parse(text: String): ServerAddress? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val host: String
            val portText: String?
            if (t.startsWith("[")) {
                val end = t.indexOf(']')
                if (end < 0) return null
                host = t.substring(1, end)
                if (!V6.matches(host)) return null
                val rest = t.substring(end + 1)
                portText = if (rest.isEmpty()) null else rest.removePrefix(":").takeIf { rest.startsWith(":") } ?: return null
            } else {
                if (t.count { it == ':' } > 1) return null
                host = t.substringBefore(':')
                portText = if (':' in t) t.substringAfter(':') else null
                if (!HOST.matches(host)) return null
            }
            val port = if (portText == null) DEFAULT_PORT else portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return ServerAddress(host, port)
        }
    }
}
