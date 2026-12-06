package com.phonelauncher.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModpackEntryTest {
    private val meta = ModMetadata(source = ModSource.MODRINTH, projectId = "AANobbMI", name = "JEI")

    @Test fun aDependencysGoneMarkIsNeverSaved() {
        val json = Json { encodeDefaults = true }
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "DeLeTeD1", gone = true)
        val text = json.encodeToString(ModMetadata.serializer(), meta.copy(dependencies = listOf(dep)))
        assertFalse(text, "gone" in text)
        assertFalse(json.decodeFromString(ModMetadata.serializer(), text).dependencies.single().gone)
    }

    @Test fun optionalDefaultsToFalseAndOldJsonWithABlockedFlagStillReads() {
        val old = """{"meta":{"source":"MODRINTH","projectId":"AANobbMI","name":"JEI"},"path":"mods/jei.jar","blocked":true}"""
        val entry = Json { ignoreUnknownKeys = true }.decodeFromString(ModpackEntry.serializer(), old)
        assertFalse(entry.optional)
        assertEquals(CompatVerdict.UNKNOWN, entry.verdict)
    }

    @Test fun optionalRoundTrips() {
        val entry = ModpackEntry(meta, "mods/jei.jar", optional = true)
        val back = Json.decodeFromString(ModpackEntry.serializer(), Json.encodeToString(ModpackEntry.serializer(), entry))
        assertTrue(back.optional)
        assertEquals(entry, back)
    }
}
