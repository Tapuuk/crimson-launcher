package com.phonelauncher.app

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class IndonesianLocaleTest {
    private fun localized(tag: String): Pair<String, String> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        val res = base.createConfigurationContext(cfg).resources
        return res.getString(R.string.cancel) to res.getString(com.phonelauncher.engine.R.string.controls_edit)
    }

    @Test
    @Config(sdk = [26])
    fun indonesianResolvesOnApi26() {
        assertEquals("Batal" to "Sunting kendali", localized("id"))
        assertEquals("Batal" to "Sunting kendali", localized("id-ID"))
        assertEquals("Batal" to "Sunting kendali", localized("in"))
        assertEquals("Batal" to "Sunting kendali", localized("in-ID"))
    }

    @Test
    @Config(sdk = [35])
    fun indonesianResolvesOnApi35() {
        assertEquals("Batal" to "Sunting kendali", localized("id"))
        assertEquals("Batal" to "Sunting kendali", localized("id-ID"))
        assertEquals("Batal" to "Sunting kendali", localized("in"))
        assertEquals("Batal" to "Sunting kendali", localized("in-ID"))
    }
}
