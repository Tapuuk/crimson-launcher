package com.phonelauncher.compat.scan

import com.phonelauncher.core.model.Loader
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal enum class DescriptorFormat { FABRIC, QUILT, FORGE_TOML, NEOFORGE_TOML, LEGACY_FORGE }

internal enum class DepSyntax { FABRIC, MAVEN, EXACT }

internal enum class DepKind { REQUIRED, OPTIONAL, INCOMPATIBLE }

internal data class DeclaredDependency(
    val modId: String,
    val kind: DepKind,
    /** Version requirements; any one satisfying is enough. Empty means any version. */
    val versions: List<String>,
    val syntax: DepSyntax,
)

internal data class ModDescriptor(
    val format: DescriptorFormat,
    val modId: String?,
    val version: String?,
    val name: String?,
    val provides: List<String> = emptyList(),
    val dependencies: List<DeclaredDependency> = emptyList(),
    val mixinConfigs: List<String> = emptyList(),
    val environment: String? = null,
    val iconPath: String? = null,
)

internal fun ModDescriptor.loaders(): Set<Loader> = when (format) {
    DescriptorFormat.FABRIC -> setOf(Loader.FABRIC)
    DescriptorFormat.QUILT -> setOf(Loader.QUILT)
    DescriptorFormat.NEOFORGE_TOML -> setOf(Loader.NEOFORGE)
    DescriptorFormat.LEGACY_FORGE -> setOf(Loader.FORGE)
    DescriptorFormat.FORGE_TOML -> {
        val reqNeo = dependencies.any { it.modId.equals("neoforge", ignoreCase = true) && it.kind == DepKind.REQUIRED }
        val reqForge = dependencies.any { it.modId.equals("forge", ignoreCase = true) && it.kind == DepKind.REQUIRED }
        when {
            reqNeo && reqForge -> setOf(Loader.FORGE, Loader.NEOFORGE)
            reqNeo -> setOf(Loader.NEOFORGE)
            else -> setOf(Loader.FORGE)
        }
    }
}

internal data class MixinConfig(val name: String, val pkg: String?, val classes: List<String>)

@OptIn(ExperimentalSerializationApi::class)
internal object Descriptors {
    val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        allowComments = true
        allowTrailingComma = true
    }

    fun fabric(text: String): ModDescriptor? {
        val o = parseObject(text) ?: return null
        val deps = mutableListOf<DeclaredDependency>()
        fun addAll(key: String, kind: DepKind) {
            (o[key] as? JsonObject)?.forEach { (id, v) -> deps += DeclaredDependency(id, kind, strings(v), DepSyntax.FABRIC) }
        }
        addAll("depends", DepKind.REQUIRED)
        addAll("recommends", DepKind.OPTIONAL)
        addAll("suggests", DepKind.OPTIONAL)
        addAll("breaks", DepKind.INCOMPATIBLE)
        val mixins = (o["mixins"] as? JsonArray)?.mapNotNull { e ->
            when (e) {
                is JsonPrimitive -> e.contentOrNull
                is JsonObject -> e.str("config")
                else -> null
            }
        }.orEmpty()
        return ModDescriptor(
            format = DescriptorFormat.FABRIC,
            modId = o.str("id"),
            version = o.str("version"),
            name = o.str("name"),
            provides = strings(o["provides"]),
            dependencies = deps,
            mixinConfigs = mixins,
            environment = o.str("environment")?.lowercase(),
            iconPath = iconPath(o["icon"]),
        )
    }

    /** Forge and NeoForge jar-in-jar metadata: the artifact names of the bundled jars, which mods use as ids too. */
    fun jarJarArtifacts(text: String): List<String> {
        val o = parseObject(text) ?: return emptyList()
        return (o["jars"] as? JsonArray).orEmpty().mapNotNull { e ->
            ((e as? JsonObject)?.get("identifier") as? JsonObject)?.str("artifact")
        }
    }

    fun quilt(text: String): ModDescriptor? {
        val root = parseObject(text) ?: return null
        val q = root["quilt_loader"] as? JsonObject ?: return null
        val meta = q["metadata"] as? JsonObject
        val deps = mutableListOf<DeclaredDependency>()
        fun read(e: JsonElement?, kind: DepKind) {
            val items = when (e) {
                is JsonArray -> e.toList()
                null -> emptyList()
                else -> listOf(e)
            }
            for (item in items) {
                when (item) {
                    is JsonPrimitive -> item.contentOrNull?.let { deps += DeclaredDependency(it, kind, emptyList(), DepSyntax.FABRIC) }
                    is JsonObject -> {
                        val id = item.str("id") ?: continue
                        val optional = (item["optional"] as? JsonPrimitive)?.booleanOrNull == true
                        val k = if (kind == DepKind.REQUIRED && optional) DepKind.OPTIONAL else kind
                        deps += DeclaredDependency(id, k, strings(item["versions"]), DepSyntax.FABRIC)
                    }
                    else -> {}
                }
            }
        }
        read(q["depends"], DepKind.REQUIRED)
        read(q["breaks"], DepKind.INCOMPATIBLE)
        val provides = when (val p = q["provides"]) {
            is JsonArray -> p.mapNotNull { (it as? JsonPrimitive)?.contentOrNull ?: (it as? JsonObject)?.str("id") }
            else -> emptyList()
        }
        return ModDescriptor(
            format = DescriptorFormat.QUILT,
            modId = q.str("id"),
            version = q.str("version"),
            name = meta?.str("name"),
            provides = provides,
            dependencies = deps,
            mixinConfigs = strings(root["mixin"]),
            iconPath = iconPath(meta?.get("icon")),
        )
    }

    /** META-INF/mods.toml (Forge, early NeoForge) or META-INF/neoforge.mods.toml. */
    fun modsToml(text: String, neoforgeFile: Boolean, implementationVersion: String?): ModDescriptor? {
        val doc = try {
            MiniToml.parse(text)
        } catch (_: TomlException) {
            return null
        } catch (_: RuntimeException) {
            return null
        }
        val mods = (doc["mods"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        val first = mods.firstOrNull()
        val modId = first?.get("modId") as? String
        val version = (first?.get("version") as? String)?.let {
            if (it.contains("\${file.jarVersion}")) implementationVersion?.let { v -> it.replace("\${file.jarVersion}", v) } else it
        }
        val deps = mutableListOf<DeclaredDependency>()
        val depTable = doc["dependencies"] as? Map<*, *>
        for (mod in mods) {
            val id = mod["modId"] as? String ?: continue
            val list = (depTable?.entries?.firstOrNull { (k, _) -> k.toString().equals(id, ignoreCase = true) }?.value as? List<*>)
                ?.filterIsInstance<Map<*, *>>().orEmpty()
            for (d in list) {
                val depId = d["modId"] as? String ?: continue
                if ((d["side"] as? String)?.uppercase() == "SERVER") continue
                val type = (d["type"] as? String)?.lowercase()
                val kind = when {
                    type == "required" -> DepKind.REQUIRED
                    type == "incompatible" -> DepKind.INCOMPATIBLE
                    type != null -> DepKind.OPTIONAL
                    d["mandatory"] == true -> DepKind.REQUIRED
                    d["mandatory"] == false -> DepKind.OPTIONAL
                    else -> DepKind.REQUIRED
                }
                val range = (d["versionRange"] as? String).orEmpty()
                deps += DeclaredDependency(depId, kind, listOfNotNull(range.ifEmpty { null }), DepSyntax.MAVEN)
            }
        }
        val mixins = (doc["mixins"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { it["config"] as? String }.orEmpty()
        val logoFile = mods.firstNotNullOfOrNull { (it["logoFile"] as? String)?.trim()?.takeIf(String::isNotEmpty) }
            ?: (doc["logoFile"] as? String)?.trim()?.takeIf(String::isNotEmpty)
        return ModDescriptor(
            format = if (neoforgeFile) DescriptorFormat.NEOFORGE_TOML else DescriptorFormat.FORGE_TOML,
            modId = modId,
            version = version,
            name = first?.get("displayName") as? String,
            provides = mods.drop(1).mapNotNull { it["modId"] as? String },
            dependencies = deps,
            mixinConfigs = mixins,
            iconPath = logoFile,
        )
    }

    /** mcmod.info from Forge 1.12 and older. */
    fun legacyForge(text: String): ModDescriptor? {
        val e = try {
            json.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
        val list = when (e) {
            is JsonArray -> e
            is JsonObject -> e["modList"] as? JsonArray ?: return null
            else -> return null
        }
        val o = list.firstOrNull() as? JsonObject ?: return null
        val mc = o.str("mcversion")?.takeUnless { it.contains("\${") }
        val deps = listOfNotNull(mc?.let { DeclaredDependency("minecraft", DepKind.REQUIRED, listOf(it), DepSyntax.EXACT) })
        return ModDescriptor(
            DescriptorFormat.LEGACY_FORGE, o.str("modid"), o.str("version"), o.str("name"),
            provides = list.drop(1).mapNotNull { (it as? JsonObject)?.str("modid") }, dependencies = deps,
            iconPath = o.str("logoFile")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private val LEGACY_LOADER_IDS = setOf("forge", "minecraft", "minecraftforge", "fml", "mcp")
    private val LEGACY_ID = Regex("[A-Za-z0-9_.\\-]+")

    /** The required mods named by `@Mod(dependencies = "required-after:id@[range];...")`, read from a class's constant pool strings. */
    fun legacyDependencies(utf8: List<String>): List<DeclaredDependency> {
        val out = LinkedHashMap<String, DeclaredDependency>()
        for (s in utf8) {
            if (!s.contains("required")) continue
            for (part in s.split(';')) {
                val p = part.trim()
                val rest = when {
                    p.startsWith("required-after:") -> p.removePrefix("required-after:")
                    p.startsWith("required:") -> p.removePrefix("required:")
                    else -> continue
                }
                val id = rest.substringBefore('@').trim()
                if (!LEGACY_ID.matches(id) || id.lowercase() in LEGACY_LOADER_IDS) continue
                val range = rest.substringAfter('@', "").trim()
                out.putIfAbsent(id, DeclaredDependency(id, DepKind.REQUIRED, if (range.isEmpty()) emptyList() else listOf(range), DepSyntax.MAVEN))
            }
        }
        return out.values.toList()
    }

    fun mixinConfig(name: String, text: String): MixinConfig? {
        val o = parseObject(text) ?: return null
        val classes = listOf("mixins", "client", "server").flatMap { strings(o[it]) }
        return MixinConfig(name, o.str("package"), classes)
    }

    fun manifest(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var lastKey: String? = null
        for (line in text.split("\r\n", "\n", "\r")) {
            if (line.startsWith(" ") && lastKey != null) {
                out[lastKey] = out[lastKey] + line.substring(1)
                continue
            }
            if (line.isEmpty()) {
                if (out.isNotEmpty()) break // main section only
                continue
            }
            val colon = line.indexOf(": ")
            if (colon <= 0) continue
            lastKey = line.substring(0, colon)
            out[lastKey] = line.substring(colon + 2)
        }
        return out
    }

    private fun parseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text.removePrefix("\uFEFF")) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun iconPath(e: JsonElement?): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        is JsonObject -> {
            val sized = e.entries.mapNotNull { (k, v) ->
                val size = k.trim().toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                val path = (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                size to path
            }
            sized.filter { it.first <= 128 }.maxByOrNull { it.first }?.second
                ?: sized.minByOrNull { it.first }?.second
        }
        else -> null
    }

    fun normalizeIconPath(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty() || '\\' in s || '\u0000' in s) return null
        while (s.startsWith("./") || s.startsWith("/")) {
            s = if (s.startsWith("./")) s.substring(2) else s.substring(1)
        }
        if (s.isEmpty()) return null
        val parts = s.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return s
    }

    private fun strings(e: JsonElement?): List<String> = when (e) {
        is JsonPrimitive -> listOfNotNull(e.contentOrNull)
        is JsonArray -> e.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> emptyList()
    }
}
