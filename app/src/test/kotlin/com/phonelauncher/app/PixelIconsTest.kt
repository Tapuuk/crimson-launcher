package com.phonelauncher.app

import com.phonelauncher.app.ui.icons.PixelIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelIconsTest {
    @Test
    fun everyIconHasUniqueKeyAndDistinctDrawable() {
        assertTrue(PixelIcons.all.isNotEmpty())
        assertEquals(20, PixelIcons.all.size)
        assertEquals(PixelIcons.all.size, PixelIcons.all.map { it.key }.toSet().size)
        assertEquals(PixelIcons.all.size, PixelIcons.all.map { it.drawable }.toSet().size)
        assertTrue(PixelIcons.all.none { it.key == "default" || it.key.startsWith("file:") })
    }

    @Test
    fun blocksFillTheTileAndItemsDoNot() {
        val itemKeys = setOf("diamond", "gold", "iron", "heart")
        for (icon in PixelIcons.all) {
            if (icon.key in itemKeys) {
                assertTrue(icon.key, icon.isItem)
            } else {
                assertFalse(icon.key, icon.isItem)
            }
        }
    }
}
