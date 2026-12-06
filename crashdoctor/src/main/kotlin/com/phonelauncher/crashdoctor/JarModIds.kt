package com.phonelauncher.crashdoctor

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Reads the mod ids a jar declares, and those it provides, from fabric.mod.json, quilt.mod.json,
 * META-INF/mods.toml and META-INF/neoforge.mods.toml, including jars nested one level under META-INF/jars.
 * Reads only descriptor entries with size caps; never loads classes.
 */
internal object JarModIds {
    private const val MAX_DESCRIPTOR = 256 * 1024
    private const val MAX_NESTED_JAR = 32 * 1024 * 1024
    private const val MAX_NESTED = 400
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json { isLenient = true; ignoreUnknownKeys = true; allowComments = true; allowTrailingComma = true }

    fun read(jar: File): Set<String> = jar.inputStream().buffered().use { read(it, nested = true) }

    private fun read(input: InputStream, nested: Boolean): Set<String> {
        val ids = LinkedHashSet<String>()
        var nestedCount = 0
        val zip = ZipInputStream(input)
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            when (val name = entry.name) {
                "fabric.mod.json" -> text(zip, MAX_DESCRIPTOR)?.let { ids += fabric(it) }
                "quilt.mod.json" -> text(zip, MAX_DESCRIPTOR)?.let { ids += quilt(it) }
                "META-INF/mods.toml", "META-INF/neoforge.mods.toml" -> text(zip, MAX_DESCRIPTOR)?.let { ids += modsToml(it) }
                else -> if (nested && name.startsWith("META-INF/jars/") && name.endsWith(".jar") && nestedCount < MAX_NESTED) {
                    nestedCount++
                    bytes(zip, MAX_NESTED_JAR)?.let { b -> runCatching { ids += read(ByteArrayInputStream(b), nested = false) } }
                }
            }
        }
        return ids.map { it.lowercase() }.toSet()
    }

    private fun text(input: InputStream, max: Int): String? = bytes(input, max)?.toString(Charsets.UTF_8)

    private fun bytes(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parse(text: String): JsonObject? = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    fun fabric(text: String): List<String> {
        val o = parse(text) ?: return emptyList()
        return listOfNotNull(o.str("id")) + strings(o["provides"])
    }

    fun quilt(text: String): List<String> {
        val loader = parse(text)?.get("quilt_loader") as? JsonObject ?: return emptyList()
        return listOfNotNull(loader.str("id")) + strings(loader["provides"])
    }

    /** Only modId lines inside [[mods]] tables; dependency tables name other mods. */
    fun modsToml(text: String): List<String> {
        val ids = ArrayList<String>()
        var inMods = false
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.startsWith("[")) {
                inMods = line.replace(" ", "") == "[[mods]]"
                continue
            }
            if (!inMods) continue
            MOD_ID.matchEntire(line)?.let { ids += it.groupValues[1] }
        }
        return ids
    }

    private val MOD_ID = Regex("""modId\s*=\s*["']([^"']+)["']""")

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun strings(e: JsonElement?): List<String> = when (e) {
        is JsonArray -> e.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> item.str("id")
                else -> null
            }
        }
        is JsonPrimitive -> listOfNotNull(e.contentOrNull)
        else -> emptyList()
    }
}
