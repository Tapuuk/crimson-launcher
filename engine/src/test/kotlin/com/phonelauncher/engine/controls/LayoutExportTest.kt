package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class LayoutExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val library by lazy { ControlLayoutLibrary(tmp.root) }

    private val mine = DefaultLayout.layout.let { l ->
        l.copy(
            lookSpeed = 1.7f,
            buttons = l.buttons.map {
                when (it.id) {
                    "jump" -> it.copy(shape = ButtonShape.CIRCLE, opacity = 0.35f, width = 72f, height = 72f)
                    "attack" -> it.copy(shape = ButtonShape.ROUNDED)
                    else -> it
                }
            } + ControlButton("bcustom1", listOf(71), x = 40f, y = 60f, width = 90f, height = 44f, opacity = 0.5f, label = "G", toggle = true, shape = ButtonShape.ROUNDED),
        )
    }

    @Test fun aSavedFileImportsBackWithCustomButtonsAndShapes() {
        val out = ByteArrayOutputStream()
        LayoutShare.writeTo(out, mine, "Bridging")
        val r = library.import(out.toString(Charsets.UTF_8.name()), "Bridging.crimson-controls.json", 2400f, 1080f, 2.75f)
        assertEquals("Bridging", r.layout.name)
        assertEquals(mine.buttons.size, r.imported)
        assertEquals(0, r.skipped)
        val loaded = library.store(r.layout.id).load()
        assertEquals(mine.buttons, loaded.buttons)
        assertEquals(1.7f, loaded.lookSpeed)
        assertEquals(ButtonShape.CIRCLE, loaded.buttons.first { it.id == "jump" }.shape)
        assertEquals(ButtonShape.ROUNDED, loaded.buttons.first { it.id == "bcustom1" }.shape)
    }

    @Test fun aSharedFileImportsBackTheSame() {
        val file = LayoutShare.write(tmp.newFolder("share"), mine, "Bridging")
        assertEquals("Bridging.crimson-controls.json", file.name)
        val r = library.import(file.readText(), file.name, 2400f, 1080f, 2.75f)
        assertEquals(mine.buttons, library.store(r.layout.id).load().buttons)
    }

    @Test fun aFileWithNoNameTakesItsFileNameWithoutOurExtension() {
        val text = LayoutShare.encode(mine, "")
        val r = library.import(text, "PvP.crimson-controls.json", 2400f, 1080f, 2.75f)
        assertEquals("PvP", r.layout.name)
        assertEquals("notes", LayoutShare.nameOf("notes.json"))
        assertEquals("PvP", LayoutShare.nameOf("PvP.CRIMSON-CONTROLS.json"))
    }

    @Test fun aVersion7LayoutReadsAsSquareButtonsInTheCurrentVersion() {
        val v7 = """{"version":7,"buttons":[
            {"id":"jump","keys":[32],"width":54,"height":54,"opacity":0.4},
            {"id":"controls","keys":[${ControlKeys.MENU}],"showInGame":true,"showInMenus":true},
            {"id":"menu-shift","keys":[340],"showInGame":false,"showInMenus":true}
        ]}"""
        val read = ControlLayoutStore.decode(v7)!!
        assertEquals(ControlLayout.VERSION, read.version)
        assertTrue(read.buttons.all { it.shape == ButtonShape.SQUARE })
        assertEquals(0.4f, read.buttons.first { it.id == "jump" }.opacity)
    }

    @Test fun savingOverAVersion7FileKeepsABackupAndAddsShapes() {
        val file = File(tmp.root, "layout.json")
        file.writeText("""{"version":7,"buttons":[{"id":"jump","keys":[32]}]}""")
        val store = ControlLayoutStore(file)
        val loaded = store.load()
        store.save(loaded.copy(buttons = loaded.buttons.map { if (it.id == "jump") it.copy(shape = ButtonShape.CIRCLE) else it }))
        assertTrue(File(tmp.root, "layout.v7.bak").isFile)
        assertEquals(ButtonShape.CIRCLE, store.load().buttons.first { it.id == "jump" }.shape)
        assertTrue(file.readText().contains("\"shape\": \"CIRCLE\""))
    }
}
