package com.phonelauncher.compat

import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.CompatRulesParser
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.rules.RulesValidationException
import com.phonelauncher.core.model.Fix
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class RulesTest {
    private val file = File("src/main/assets/compat/rules.json")

    @Test fun `bundled rules parse and validate`() {
        val parsed = CompatRulesParser.parse(file.readText())
        assertEquals(CompatRulesParser.SCHEMA_VERSION, parsed.schemaVersion)
        assertTrue(parsed.rules.size >= 100)
        assertTrue(parsed.rules.any { it.fix is Fix.SwitchRenderer })
        val rules = CompatRules(RulesSource { file.inputStream() })
        assertEquals(parsed.rules, rules.rules)
        assertNull(rules.loadError)
    }

    @Test fun `bundled rules use only keys the schema allows`() {
        val schema = Json.parseToJsonElement(File("src/main/assets/compat/rules.schema.json").readText()).jsonObject
        val ruleProps = schema["\$defs"]!!.jsonObject["rule"]!!.jsonObject["properties"]!!.jsonObject
        val matchProps = ruleProps["match"]!!.jsonObject["properties"]!!.jsonObject.keys
        val scopeProps = ruleProps["appliesTo"]!!.jsonObject["properties"]!!.jsonObject.keys
        val rules = Json.parseToJsonElement(file.readText()).jsonObject["rules"]!!.jsonArray
        for (r in rules) {
            val o = r.jsonObject
            assertTrue(o.keys.toString(), ruleProps.keys.containsAll(o.keys))
            assertTrue(matchProps.containsAll(o["match"]!!.jsonObject.keys))
            (o["appliesTo"] as? JsonObject)?.let { assertTrue(scopeProps.containsAll(it.keys)) }
            assertTrue(o["source"]!!.jsonPrimitive.content.startsWith("https://"))
        }
    }

    @Test fun `invalid rules list every problem`() {
        val bad = """
            {"schemaVersion":1,"rules":[
              {"id":"Bad Id","match":{"modrinthSlug":"Bad Slug"},"verdict":"UNKNOWN","reason":{"code":"Not-Snake","fallbackText":""},"source":"http://x"},
              {"id":"dup","match":{"modrinthId":"abc","versionRange":{"min":"one"}},"appliesTo":{"minecraft":{"max":"nope"}},"verdict":"RISKY","reason":{"code":"ok","fallbackText":"ok"},"source":"https://x"},
              {"id":"dup","match":{"modId":"m"},"verdict":"RISKY","reason":{"code":"ok","fallbackText":"ok"},"source":"https://x"}
            ]}
        """.trimIndent()
        try {
            CompatRulesParser.parse(bad)
            fail()
        } catch (e: RulesValidationException) {
            val all = e.errors.joinToString("\n")
            listOf("schemaVersion", "id must be", "match needs", "modrinthSlug needs modrinthId", "bad modrinthSlug", "UNKNOWN", "snake_case", "1-200", "https", "digits", "bad mod version", "bad Minecraft version", "duplicate")
                .forEach { assertTrue("missing '$it' in:\n$all", all.contains(it)) }
        }
    }

    @Test fun `unknown keys are rejected`() {
        val bad = """{"schemaVersion":2,"rules":[{"id":"a","match":{"modId":"m"},"verdict":"RISKY","reason":{"code":"a","fallbackText":"a"},"source":"https://x","typo":1}]}"""
        try {
            CompatRulesParser.parse(bad)
            fail()
        } catch (e: RulesValidationException) {
            assertTrue(e.errors.single().contains("not valid rules JSON"))
        }
    }

    @Test fun `a broken rules file loads as no rules`() {
        val rules = CompatRules(RulesSource { "{".byteInputStream() })
        assertEquals(emptyList<Any>(), rules.rules)
        assertTrue(rules.loadError is RulesValidationException)
    }
}
