package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ControlLayoutLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val library by lazy { ControlLayoutLibrary(tmp.root) }

    @Test fun theFolderIsResolvedOnFirstUseOnly() {
        var resolved = 0
        val lazyLibrary = ControlLayoutLibrary.inFiles { resolved++; tmp.root }
        assertEquals(0, resolved)
        assertEquals(emptyList<SavedLayout>(), lazyLibrary.list())
        lazyLibrary.create("PvP", DefaultLayout.layout)
        assertEquals(1, resolved)
        assertTrue(File(tmp.root, "controls/layouts").isDirectory)
    }

    @Test fun savedLayoutsAreListedByNameAndLoadedById() {
        assertEquals(emptyList<SavedLayout>(), library.list())
        val small = DefaultLayout.layout.copy(lookSpeed = 2f)
        val pvp = library.create("PvP", small)
        val build = library.create("building", DefaultLayout.layout)
        assertEquals(listOf(build, pvp), library.list())
        assertEquals(small.copy(name = "PvP"), library.store(pvp.id).load())
        assertEquals("PvP", library.store(pvp.id).load().name)
    }

    @Test fun noIdOrAMissingOneUsesTheDefaultLayout() {
        library.store(null).save(DefaultLayout.layout.copy(lookSpeed = 1.5f))
        assertEquals(1.5f, library.store(null).load().lookSpeed)
        assertEquals(1.5f, library.store("gone1234").load().lookSpeed)
        assertTrue(File(tmp.root, "layout.json").isFile)
    }

    @Test fun idsThatCouldLeaveTheFolderAreRefused() {
        File(tmp.root, "secret.json").writeText("{}")
        for (id in listOf("../secret", "a/b", "", "x".repeat(65))) {
            assertFalse(id, ControlLayoutLibrary.validId(id))
            assertFalse(id, library.exists(id))
        }
    }

    @Test fun newLayoutsGetTheFirstFreeNumber() {
        assertEquals("Layout 2", library.freeName { "Layout $it" })
        library.create("Layout 2", DefaultLayout.layout)
        library.create("Layout 3", DefaultLayout.layout)
        assertEquals("Layout 4", library.freeName { "Layout $it" })
    }

    @Test fun layoutsSavedBeforeTheseOptionsReadWithNoLock() {
        val old = """{"version":1,"buttons":[{"id":"move","kind":"JOYSTICK","width":120,"height":120}]}"""
        val stick = ControlLayoutStore.decode(old)!!.buttons.first { it.kind == ControlKind.JOYSTICK }
        assertFalse(stick.forwardLock)
        assertEquals("", ControlLayoutStore.decode(old)!!.name)
    }

    @Test fun aSharedLayoutImportsWithItsSettingsAndAFreeName() {
        val mine = DefaultLayout.layout.let { l ->
            l.copy(lookSpeed = 2f, hidden = true, buttons = l.buttons.map { if (it.id == "jump") it.copy(color = 0x81C784, swipeable = true) else it })
        }
        val text = LayoutShare.encode(mine, "PvP")
        library.create("PvP", DefaultLayout.layout)
        val r = library.import(text, "whatever.json", 2400f, 1080f, 2.75f)
        assertEquals("PvP (2)", r.layout.name)
        assertEquals(mine.buttons.size, r.imported)
        val loaded = library.store(r.layout.id).load()
        assertEquals(2f, loaded.lookSpeed)
        assertFalse("a shared layout arrives shown", loaded.hidden)
        assertEquals(mine.buttons, loaded.buttons)
    }

    @Test fun aHostileFileOfRepeatedIdsImportsQuicklyAndIsCutShort() {
        val one = """{"id":"a","keys":[32]}"""
        val text = """{"version":${ControlLayout.VERSION},"buttons":[""" + List(40_000) { one }.joinToString(",") + "]}"
        assertTrue(text.length < GameControls.MAX_IMPORT_BYTES)
        val started = System.nanoTime()
        val r = library.import(text, "big.json", 2400f, 1080f, 2.75f)
        library.list()
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 5)
        val ids = library.store(r.layout.id).load().buttons.map { it.id }
        assertTrue(ids.size <= ControlLayout.MAX_BUTTONS + 3)
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(listOf("a", "a-2", "a-3"), ids.take(3))
    }

    @Test fun idsThatLookLikeRenamedOnesStayUnique() {
        val layout = ControlLayout(buttons = listOf("a", "a-2", "a", "a", "a-2").map { ControlButton(it, listOf(32)) }).normalized()
        val ids = layout.buttons.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(listOf("a", "a-2", "a-3", "a-4", "a-2-2"), ids.take(5))
    }

    @Test(expected = NewerLayoutException::class)
    fun aLayoutFromANewerAppIsRefusedAsSuch() {
        library.import("""{"version":${ControlLayout.VERSION + 1},"buttons":[{"id":"a","keys":[32]}]}""", "new.json", 2400f, 1080f, 2.75f)
    }

    @Test fun aPojavFileWithAHighVersionIsStillPojavs() {
        assertFalse(ControlLayoutStore.savedByNewer("""{"version":99,"mControlDataList":[]}"""))
        assertFalse(ControlLayoutStore.savedByNewer("not json"))
    }

    @Test fun sharingKeepsOnlyTheNewestLayoutFile() {
        val share = tmp.newFolder("share")
        LayoutShare.write(share, DefaultLayout.layout, "First")
        val second = LayoutShare.write(share, DefaultLayout.layout, "Second")
        assertEquals(File(share, "layouts/Second.crimson-controls.json"), second)
        assertEquals(listOf("Second.crimson-controls.json"), File(share, "layouts").list()!!.toList())
    }

    @Test fun aPojavLayoutTakesItsFileName() {
        val text = """{"mControlDataList":[{"name":"Jump","keycodes":[32],"dynamicX":"0","dynamicY":"0","width":50,"height":50}],"mJoystickDataList":[]}"""
        val r = library.import(text, "Amethyst PvP.json", 2400f, 1080f, 2.75f)
        assertEquals("Amethyst PvP", r.layout.name)
        assertEquals(listOf(r.layout), library.list())
    }

    @Test(expected = IllegalArgumentException::class)
    fun otherJsonIsNotImported() {
        try {
            library.import("""{"hello":1}""", "notes.json", 2400f, 1080f, 2.75f)
        } finally {
            assertEquals(emptyList<SavedLayout>(), library.list())
        }
    }

    @Test fun shareFileNamesStayPlain() {
        assertEquals("PvP 2.crimson-controls.json", LayoutShare.fileName("PvP/2"))
        assertEquals("controls.crimson-controls.json", LayoutShare.fileName("../.."))
        assertEquals("Bygg-läge.crimson-controls.json", LayoutShare.fileName("Bygg-läge"))
        assertEquals(60 + LayoutShare.EXTENSION.length, LayoutShare.fileName("x".repeat(200)).length)
    }

    @Test fun aGlyphStaysReadableOnSavedColors() {
        for (rgb in listOf(0xE57373, 0xFFB74D, 0xFFF176, 0x81C784, 0x4FC3F7, 0x9575CD, 0x3C3C3C, 0xFFFFFF)) {
            val shades = BlockSkin.shades(rgb)
            assertTrue("contrast on ${Integer.toHexString(rgb)}", BlockSkin.contrast(shades.face, shades.glyph) >= 3f)
        }
    }

    @Test fun aBrokenSavedLayoutCountsAsMissingAndIsLeftAlone() {
        val broken = File(tmp.root, "layouts/bad12345.json").apply { parentFile.mkdirs(); writeText("{not json") }
        assertFalse(library.exists("bad12345"))
        assertEquals(emptyList<SavedLayout>(), library.list())
        library.store("bad12345").save(DefaultLayout.layout.copy(lookSpeed = 2f))
        assertEquals("{not json", broken.readText())
        assertEquals(2f, library.store(null).load().lookSpeed)
    }

    @Test fun aLayoutFromANewerVersionIsNotSavedOver() {
        val newer = File(tmp.root, "layout.json").apply { writeText("""{"version":99,"buttons":[{"id":"x"}]}""") }
        val store = library.store(null)
        assertEquals(DefaultLayout.layout, store.load())
        store.save(DefaultLayout.layout)
        assertEquals("""{"version":99,"buttons":[{"id":"x"}]}""", newer.readText())
    }

    @Test fun anOlderLayoutIsKeptAsABackupBeforeItIsSavedInTheNewFormat() {
        val v2 = """{"version":2,"buttons":[{"id":"move","kind":"JOYSTICK","width":120,"height":120}]}"""
        File(tmp.root, "layout.json").writeText(v2)
        val store = library.store(null)
        store.save(store.load())
        assertEquals(v2, File(tmp.root, "layout.v2.bak").readText())
        assertEquals(ControlLayout.VERSION, store.load().version)
        store.save(store.load().copy(lookSpeed = 2f))
        assertEquals("the backup is the old file, not a later save", v2, File(tmp.root, "layout.v2.bak").readText())
    }

    @Test fun aVersion3LayoutIsBackedUpBeforeSwipeAndColorAreSavedIntoIt() {
        val v3 = """{"version":3,"buttons":[{"id":"jump","keys":[32]}]}"""
        val saved = library.create("Mine", DefaultLayout.layout)
        val file = File(tmp.root, "layouts/${saved.id}.json").apply { writeText(v3) }
        val store = library.store(saved.id)
        store.save(store.load().let { l -> l.copy(buttons = l.buttons.map { it.copy(swipeable = true, color = 0x81C784) }) })
        assertEquals(v3, File(tmp.root, "layouts/${saved.id}.v3.bak").readText())
        assertTrue(file.readText().contains("\"version\": ${ControlLayout.VERSION}"))
    }
}
