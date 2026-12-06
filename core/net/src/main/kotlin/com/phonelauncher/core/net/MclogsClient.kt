package com.phonelauncher.core.net

import com.phonelauncher.core.model.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject

/** mclo.gs refused the log or answered with something that isn't a paste. [reason] is their error text, when they gave one. */
class LogUploadException(val reason: String?) : IOException(reason ?: "Upload failed")

/** Posts a log to mclo.gs, which makes it public under the returned link. */
class MclogsClient internal constructor(
    private val client: OkHttpClient,
    private val io: CoroutineDispatcher,
    private val endpoint: HttpUrl,
) {
    @Inject
    constructor(@LogUploadClient client: OkHttpClient, @IoDispatcher io: CoroutineDispatcher) : this(client, io, ENDPOINT.toHttpUrl())

    /** Uploads [content], cut to mclo.gs's limits by [fit], and returns the paste's page URL. */
    suspend fun upload(content: String): String = withContext(io) {
        val request = Request.Builder().url(endpoint).post(FormBody.Builder().add("content", fit(content)).build()).build()
        client.newCall(request).execute().use { response ->
            val body = response.body.string()
            val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            val url = json?.text("url")
            if (json?.get("success")?.jsonPrimitive?.booleanOrNull == true && url != null && url.startsWith("https://")) return@withContext url
            throw LogUploadException(json?.text("error") ?: if (!response.isSuccessful) "HTTP ${response.code}" else null)
        }
    }

    private fun JsonObject.text(key: String): String? = runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()

    companion object {
        const val ENDPOINT = "https://api.mclo.gs/1/log"

        /** From https://api.mclo.gs/1/limits. */
        const val MAX_LINES = 25_000
        const val MAX_BYTES = 10_485_760

        /** How long mclo.gs keeps a paste, also from its limits. */
        const val STORAGE_DAYS = 90

        /**
         * Returns [text] unchanged when it is within [maxLines] lines and [maxBytes] UTF-8 bytes. Otherwise keeps
         * whole lines from the start and the end, about half the room each, with one line between them saying how
         * many were left out. The start has the versions and mods, the end has the crash.
         */
        fun fit(text: String, maxLines: Int = MAX_LINES, maxBytes: Int = MAX_BYTES): String {
            val lines = text.split('\n')
            val sizes = IntArray(lines.size) { utf8Length(lines[it]) + 1 }
            if (lines.size <= maxLines && sizes.sum() - 1 <= maxBytes) return text
            val lineRoom = maxLines - 1
            val byteRoom = maxBytes - (utf8Length(marker(lines.size)) + 1)
            var head = 0
            var headBytes = 0L
            while (head < lines.size && head < lineRoom / 2 && headBytes + sizes[head] <= byteRoom / 2) headBytes += sizes[head++]
            var tail = 0
            var bytes = headBytes
            while (lines.size - tail - 1 >= head && head + tail < lineRoom && bytes + sizes[lines.size - tail - 1] <= byteRoom) {
                bytes += sizes[lines.size - tail - 1]
                tail++
            }
            val out = StringBuilder()
            for (i in 0 until head) out.append(lines[i]).append('\n')
            out.append(marker(lines.size - head - tail))
            for (i in lines.size - tail until lines.size) out.append('\n').append(lines[i])
            return out.toString()
        }

        private fun marker(cut: Int) = "[... $cut lines left out to fit mclo.gs's size limit ...]"

        private fun utf8Length(s: String): Int {
            var n = 0
            var i = 0
            while (i < s.length) {
                val c = s[i]
                n += when {
                    c.code < 0x80 -> 1
                    c.code < 0x800 -> 2
                    Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                    else -> 3
                }
                i++
            }
            return n
        }
    }
}
