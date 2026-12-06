package com.phonelauncher.app

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.ui.theme.SystemFonts
import com.phonelauncher.app.ui.theme.deviceFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemFontsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = createFontFamilyResolver(context)

    private fun width(typeface: Typeface) = Paint().apply { this.typeface = typeface; textSize = 100f }.measureText("Hamburgefontsiv 0123")

    private fun resolve(family: FontFamily, weight: FontWeight = FontWeight.Normal) = resolver.resolve(family, weight).value as Typeface

    @Test
    fun reportsWhatThisDeviceResolves() {
        Log.i("SystemFontsTest", "api=${Build.VERSION.SDK_INT} ${SystemFonts.read(context.resources)}")
    }

    @Test
    fun missingOrUnknownFamiliesFallBackToDefault() {
        assertNull(SystemFonts.installed(null))
        assertNull(SystemFonts.installed(" "))
        assertNull(SystemFonts.installed("no-such-family-on-any-phone"))
        assertEquals(FontFamily.Default, deviceFamily(null))
    }

    @Test
    fun anInstalledFamilyIsUsedForText() {
        assertEquals("serif", SystemFonts.installed("serif"))
        val serif = resolve(deviceFamily("serif"))
        assertEquals(width(Typeface.create("serif", Typeface.NORMAL)), width(serif), 0.01f)
        assertNotEquals(width(Typeface.DEFAULT), width(serif), 0.01f)
    }

    @Test
    fun weightsGoThroughTheSameFamily() {
        val bold = resolve(deviceFamily("serif"), FontWeight.Bold)
        assertEquals(width(Typeface.create("serif", Typeface.BOLD)), width(bold), 0.01f)
        if (Build.VERSION.SDK_INT >= 28) assertEquals(700, bold.weight)
    }
}
