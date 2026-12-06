package com.phonelauncher.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SustainedPerformanceDefaultTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun read(text: String) = json.decodeFromString(AppSettings.serializer(), text).launchDefaults

    @Test
    fun savedFalseFromTheOldKeyReadsAsAuto() {
        assertNull(read("""{"launchDefaults":{"maxHeapMb":2048,"sustainedPerformance":false}}""").sustainedPerformance)
        assertEquals(2048, read("""{"launchDefaults":{"maxHeapMb":2048,"sustainedPerformance":false}}""").maxHeapMb)
        assertNull(read("""{}""").sustainedPerformance)
    }

    @Test
    fun choicesSurviveASaveAndLoad() {
        for (choice in listOf(null, true, false)) {
            val saved = json.encodeToString(AppSettings.serializer(), AppSettings(launchDefaults = LaunchDefaults(sustainedPerformance = choice)))
            assertEquals(choice, read(saved).sustainedPerformance)
        }
    }
}
