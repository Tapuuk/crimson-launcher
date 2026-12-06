package com.phonelauncher.app.ui.components

import com.phonelauncher.app.ui.icons.storedFrame
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandIconsTest {
    private val packSources = listOf(ModSource.MODRINTH, ModSource.ATLAUNCHER, ModSource.TECHNIC)

    @Test
    fun everyLoaderAndPackSourceHasItsOwnMark() {
        val marks = Loader.entries.map(::loaderIcon) + packSources.map(::sourceIcon)
        assertEquals(marks.size, marks.toSet().size)
        assertEquals(marks.size, marks.map { it.name }.toSet().size)
        marks.forEach {
            assertEquals(24f, it.viewportWidth)
            assertEquals(24f, it.viewportHeight)
            assertTrue(it.name, it.root.size > 0)
        }
    }

    @Test
    fun sourcesWithoutAMarkKeepTheGenericIcon() {
        val generic = sourceIcon(ModSource.LOCAL)
        assertEquals(generic, sourceIcon(ModSource.BROWSER))
        packSources.forEach { assertNotEquals(generic, sourceIcon(it)) }
    }

    @Test
    fun frameRowShowsEachShapeOnceAndTheLoaderFrameStoresNull() {
        Loader.entries.forEach { loader ->
            val shown = IconFrame.entries
            assertEquals("$loader shows a duplicate frame", shown.size, shown.toSet().size)
            assertEquals(1, shown.count { it == defaultIconFrame(loader) })
            assertNull(storedFrame(loader, defaultIconFrame(loader)))
            shown.filter { it != defaultIconFrame(loader) }.forEach { assertEquals(it, storedFrame(loader, it)) }
        }
    }
}
