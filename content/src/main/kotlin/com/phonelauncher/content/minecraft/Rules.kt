package com.phonelauncher.content.minecraft

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import com.phonelauncher.content.http.ContentJson

/**
 * The engine runs the game in a Linux-like environment, so rules are evaluated for os "linux".
 * Mojang only names "x86" as an arch, which never matches a phone.
 */
data class RuleEnv(
    val osName: String = "linux",
    val arch: String = "arm64",
    val features: Set<String> = emptySet(),
)

object Rules {
    fun allowed(rules: List<Rule>?, env: RuleEnv = RuleEnv()): Boolean {
        if (rules.isNullOrEmpty()) return true
        var allow = false
        for (rule in rules) {
            if (matches(rule, env)) allow = rule.action == "allow"
        }
        return allow
    }

    private fun matches(rule: Rule, env: RuleEnv): Boolean {
        rule.os?.let { os ->
            if (os.name != null && os.name != env.osName) return false
            if (os.arch != null && os.arch != env.arch) return false
        }
        rule.features?.forEach { (feature, wanted) ->
            if ((feature in env.features) != wanted) return false
        }
        return true
    }

    /** Flattens Mojang's argument list, keeping `${placeholders}` for the engine to fill. */
    fun arguments(list: List<JsonElement>, env: RuleEnv = RuleEnv()): List<String> = buildList {
        for (element in list) {
            when (element) {
                is JsonPrimitive -> add(element.content)
                is JsonObject -> {
                    val rules = element["rules"]?.let { ContentJson.decodeFromJsonElement<List<Rule>>(it) }
                    if (!allowed(rules, env)) continue
                    when (val value = element["value"]) {
                        is JsonPrimitive -> add(value.content)
                        is JsonArray -> value.forEach { add(it.jsonPrimitive.content) }
                        else -> Unit
                    }
                }
                is JsonArray -> Unit
            }
        }
    }
}
