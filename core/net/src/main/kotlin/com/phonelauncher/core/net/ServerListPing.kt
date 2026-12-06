package com.phonelauncher.core.net

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.ServerAddress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

class ServerStatus(
    /** The MOTD with `§` formatting codes, the form older servers send and the UI renders. */
    val motd: String,
    val versionName: String?,
    val protocol: Int?,
    val online: Int?,
    val max: Int?,
    val sample: List<String>,
    /** PNG bytes of the server's 64×64 icon. */
    val favicon: ByteArray?,
    val latencyMs: Long,
)

/** Server List Ping (handshake, status request, ping), the protocol the game's server list uses since 1.7. */
@Singleton
class ServerListPing internal constructor(
    private val guard: NetworkGuard,
    private val io: CoroutineDispatcher,
    private val srv: SrvLookup,
) {
    @Inject constructor(guard: NetworkGuard, @IoDispatcher io: CoroutineDispatcher) : this(guard, io, PlatformSrvLookup)

    /**
     * Gives up after [deadlineMs] in all, however slowly the server trickles bytes; cancelling closes the
     * socket, so a blocked read ends at once.
     */
    suspend fun ping(userAddress: String, timeoutMs: Int = TIMEOUT_MS, deadlineMs: Long = DEADLINE_MS): ServerStatus {
        val target = guard.serverPingTarget(userAddress) ?: throw IOException("Not a server address: $userAddress")
        return withTimeoutOrNull(deadlineMs) {
            try {
                status(target, connectTarget(userAddress, target), timeoutMs)
            } catch (e: IOException) {
                if (isActive) throw e else null
            }
        } ?: throw IOException("No answer from $userAddress in $deadlineMs ms")
    }

    /** Like the game, an address without a port first tries its `_minecraft._tcp` SRV record. */
    private suspend fun connectTarget(userAddress: String, target: ServerAddress): ServerAddress {
        if (hasPort(userAddress) || isIpLiteral(target.host)) return target
        val record = DnsMessage.pickSrv(srv.lookup("_minecraft._tcp.${target.host}")) ?: return target
        return guard.serverPingTarget("${record.target.trimEnd('.')}:${record.port}") ?: target
    }

    private suspend fun status(target: ServerAddress, connect: ServerAddress, timeoutMs: Int): ServerStatus = coroutineScope {
        val socket = Socket()
        val closer = launch { try { awaitCancellation() } finally { socket.close() } }
        try {
            withContext(io) {
                socket.soTimeout = timeoutMs
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(connect.host, connect.port), timeoutMs)
                exchange(target, socket.getInputStream(), socket.getOutputStream())
            }
        } finally {
            closer.cancel()
            socket.close()
        }
    }

    companion object {
        const val TIMEOUT_MS = 5_000
        const val DEADLINE_MS = 10_000L
        private const val MAX_PACKET = 1 shl 21
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        internal fun hasPort(userAddress: String) = ':' in userAddress.trim().substringAfterLast(']')

        private fun isIpLiteral(host: String) = ':' in host || IPV4.matches(host)

        internal fun exchange(target: ServerAddress, input: InputStream, output: OutputStream, now: () -> Long = System::nanoTime): ServerStatus {
            val inp = DataInputStream(input.buffered())
            val out = DataOutputStream(output.buffered())
            val started = now()
            out.write(packet(0) {
                writeVarInt(it, -1)
                writeString(it, target.host)
                it.writeShort(target.port)
                writeVarInt(it, 1)
            })
            out.write(packet(0) {})
            out.flush()
            val (id, body) = readPacket(inp)
            if (id != 0) throw IOException("Unexpected packet $id")
            val text = readString(DataInputStream(body.inputStream()))
            val statusMs = (now() - started) / 1_000_000
            val latency = runCatching {
                val payload = System.currentTimeMillis()
                val sent = now()
                out.write(packet(1) { it.writeLong(payload) })
                out.flush()
                val (pid, pong) = readPacket(inp)
                if (pid != 1 || DataInputStream(pong.inputStream()).readLong() != payload) throw IOException("Bad pong")
                (now() - sent) / 1_000_000
            }.getOrDefault(statusMs)
            return parseStatus(text, latency)
        }

        fun parseStatus(text: String, latencyMs: Long): ServerStatus {
            val root = json.parseToJsonElement(text).jsonObject
            val version = root["version"] as? JsonObject
            val players = root["players"] as? JsonObject
            val favicon = (root["favicon"] as? JsonPrimitive)?.contentOrNull
                ?.substringAfter("base64,", "")?.takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.getMimeDecoder().decode(it) }.getOrNull() }
            return ServerStatus(
                motd = root["description"]?.let { legacyText(it) }.orEmpty(),
                versionName = (version?.get("name") as? JsonPrimitive)?.contentOrNull,
                protocol = (version?.get("protocol") as? JsonPrimitive)?.intOrNull,
                online = (players?.get("online") as? JsonPrimitive)?.intOrNull,
                max = (players?.get("max") as? JsonPrimitive)?.intOrNull,
                sample = (players?.get("sample") as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull },
                favicon = favicon,
                latencyMs = latencyMs,
            )
        }

        private val COLORS = listOf(
            "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
            "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white",
        )
        private val STYLES = listOf("obfuscated" to 'k', "bold" to 'l', "strikethrough" to 'm', "underlined" to 'n', "italic" to 'o')

        /** Flattens a chat component into `§`-coded text; hex colors have no code and are dropped. */
        fun legacyText(component: JsonElement): String = StringBuilder().also { flatten(component, null, emptySet(), it) }.toString()

        private fun flatten(e: JsonElement, color: Char?, styles: Set<Char>, out: StringBuilder) {
            when (e) {
                is JsonPrimitive -> emit(e.contentOrNull.orEmpty(), color, styles, out)
                is JsonArray -> {
                    val first = e.firstOrNull() ?: return
                    flatten(first, color, styles, out)
                    e.drop(1).forEach { flatten(it, colorOf(first) ?: color, styles + stylesOf(first, styles), out) }
                }
                is JsonObject -> {
                    val c = colorOf(e) ?: color
                    val s = stylesOf(e, styles)
                    val text = (e["text"] as? JsonPrimitive)?.contentOrNull
                        ?: (e["translate"] as? JsonPrimitive)?.let { (e["fallback"] as? JsonPrimitive)?.contentOrNull ?: it.contentOrNull }
                    if (text != null) emit(text, c, s, out)
                    (e["extra"] as? JsonArray)?.forEach { flatten(it, c, s, out) }
                }
            }
        }

        private fun colorOf(e: JsonElement): Char? =
            ((e as? JsonObject)?.get("color") as? JsonPrimitive)?.contentOrNull?.let { COLORS.indexOf(it) }
                ?.takeIf { it >= 0 }?.let { "0123456789abcdef"[it] }

        private fun stylesOf(e: JsonElement, inherited: Set<Char>): Set<Char> {
            val o = e as? JsonObject ?: return inherited
            var s = inherited
            for ((key, code) in STYLES) {
                when ((o[key] as? JsonPrimitive)?.booleanOrNull) {
                    true -> s = s + code
                    false -> s = s - code
                    null -> Unit
                }
            }
            return s
        }

        private fun emit(text: String, color: Char?, styles: Set<Char>, out: StringBuilder) {
            if (text.isEmpty()) return
            if (color != null || styles.isNotEmpty() || out.isNotEmpty()) {
                out.append("§r")
                color?.let { out.append('§').append(it) }
                styles.sorted().forEach { out.append('§').append(it) }
            }
            out.append(text)
        }

        private fun packet(id: Int, body: (DataOutputStream) -> Unit): ByteArray {
            val payload = ByteArrayOutputStream().also { b -> DataOutputStream(b).let { writeVarInt(it, id); body(it); it.flush() } }.toByteArray()
            return ByteArrayOutputStream().also { b ->
                DataOutputStream(b).let { writeVarInt(it, payload.size); it.write(payload); it.flush() }
            }.toByteArray()
        }

        private fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
            val length = readVarInt(input)
            if (length !in 1..MAX_PACKET) throw IOException("Bad packet length $length")
            val bytes = ByteArray(length).also { input.readFully(it) }
            val body = DataInputStream(bytes.inputStream())
            val id = readVarInt(body)
            return id to body.readBytes()
        }

        internal fun writeVarInt(out: DataOutputStream, value: Int) {
            var v = value
            while (true) {
                if (v and 0x7f.inv() == 0) {
                    out.writeByte(v)
                    return
                }
                out.writeByte((v and 0x7f) or 0x80)
                v = v ushr 7
            }
        }

        internal fun readVarInt(input: DataInputStream): Int {
            var value = 0
            for (i in 0 until 5) {
                val b = input.read()
                if (b < 0) throw EOFException()
                value = value or ((b and 0x7f) shl (7 * i))
                if (b and 0x80 == 0) return value
            }
            throw IOException("VarInt too long")
        }

        private fun writeString(out: DataOutputStream, s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeVarInt(out, bytes.size)
            out.write(bytes)
        }

        private fun readString(input: DataInputStream): String {
            val n = readVarInt(input)
            if (n !in 0..MAX_PACKET) throw IOException("Bad string length $n")
            return ByteArray(n).also { input.readFully(it) }.toString(Charsets.UTF_8)
        }
    }
}
