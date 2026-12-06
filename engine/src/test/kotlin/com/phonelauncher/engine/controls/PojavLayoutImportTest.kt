package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PojavLayoutImportTest {
    @Test fun formulasEvaluateLikeExp4j() {
        assertEquals(7f, PojavLayoutImport.Formula("1 + 2 * 3", 2f).evaluate(), 0.001f)
        assertEquals(-3f, PojavLayoutImport.Formula("-(1 + 2)", 2f).evaluate(), 0.001f)
        assertEquals(20f, PojavLayoutImport.Formula("px(10)", 2f).evaluate(), 0.001f)
        assertEquals(5f, PojavLayoutImport.Formula("dp(10)", 2f).evaluate(), 0.001f)
        assertEquals(0.5f, PojavLayoutImport.Formula("1.0E-1 * 5", 2f).evaluate(), 0.001f)
        assertEquals(-4f, PojavLayoutImport.Formula("-2^2", 2f).evaluate(), 0.001f)
        assertEquals(0.001f, PojavLayoutImport.Formula("10^-3", 2f).evaluate(), 0.00001f)
        assertEquals(3f, PojavLayoutImport.Formula("abs(1 - 4) % 4", 2f).evaluate(), 0.001f)
    }

    @Test fun aSmallLayoutLandsWhereItsFormulasSay() {
        val json = """
            {"version":8,"scaledAt":100,"mControlDataList":[
              {"name":"Jump","keycodes":[32,0,0,0],"dynamicX":"${'$'}{right} - ${'$'}{margin}","dynamicY":"${'$'}{bottom}","width":50,"height":50,"opacity":0.5,"isToggle":false,"displayInGame":true,"displayInMenu":false},
              {"name":"Esc","keycodes":[256],"dynamicX":"0","dynamicY":"0","width":40,"height":30,"displayInMenu":true},
              {"name":"Virtual mouse","keycodes":[-5],"dynamicX":"0","dynamicY":"0","width":40,"height":30}
            ],"mJoystickDataList":[{"dynamicX":"px(8)","dynamicY":"${'$'}{bottom}","width":100,"height":100}],"mDrawerDataList":[]}
        """.trimIndent()
        val d = 2f
        val r = PojavLayoutImport.read(json, 1600f, 720f, d)
        assertEquals(4, r.imported)
        assertEquals(0, r.skipped)
        assertEquals(listOf(ControlKeys.VIRTUAL_MOUSE), r.layout.buttons.first { it.label == "Virtual mouse" }.keys)
        val jump = r.layout.buttons.first { it.label == "Jump" }
        assertEquals(listOf(32), jump.keys)
        assertEquals(1600f - 100f - 4f, jump.left(1600f, d), 0.01f)
        assertEquals(720f - 100f, jump.top(720f, d), 0.01f)
        assertEquals(0.5f, jump.opacity)
        val esc = r.layout.buttons.first { it.label == "Esc" }
        assertTrue(esc.showInMenus)
        assertEquals(0f, esc.left(1600f, d), 0.01f)
        val stick = r.layout.buttons.single { it.kind == ControlKind.JOYSTICK }
        assertEquals(16f, stick.left(1600f, d), 0.01f)
        assertFalse(stick.forwardLock)
        assertTrue("the controls menu is added so the editor stays reachable", r.layout.buttons.any { ControlKeys.MENU in it.keys })
    }

    @Test fun aJoystickWithForwardLockLocks() {
        val json = """{"mControlDataList":[],"mJoystickDataList":[{"dynamicX":"0","dynamicY":"0","width":100,"height":100,"forwardLock":true}]}"""
        val stick = PojavLayoutImport.read(json, 1600f, 720f, 2f).layout.buttons.single { it.kind == ControlKind.JOYSTICK }
        assertTrue(stick.forwardLock)
    }

    @Test fun amethystsDefaultLayoutImports() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "third_party/amethyst/app_pojavlauncher/src/main/assets/default.json") }
            .first { it.exists() }
        val w = 2400f
        val h = 1080f
        val d = 2.75f
        val r = PojavLayoutImport.read(file.readText(), w, h, d)
        // 16 buttons and a joystick; the editor's welcome text and the drawer are left out.
        assertEquals(16, r.imported)
        assertEquals(2, r.skipped)
        for (b in r.layout.buttons) {
            assertTrue("${b.label} inside horizontally", b.left(w, d) >= -0.5f && b.left(w, d) + b.width * d <= w + 0.5f)
            assertTrue("${b.label} inside vertically", b.top(h, d) >= -0.5f && b.top(h, d) + b.height * d <= h + 0.5f)
        }
        val jump = r.layout.buttons.first { it.keys == listOf(K.GLFW_KEY_SPACE.toInt()) }
        assertEquals(Align.END, jump.alignX)
        assertNull(r.layout.buttons.firstOrNull { it.keys.isEmpty() && it.kind == ControlKind.BUTTON })
    }

    @Test fun hideControlsPassThroughAndForwardLockCarryOver() {
        val json = """
            {"version":8,"mControlDataList":[
              {"name":"Hide","keycodes":[-2],"dynamicX":"0","dynamicY":"0","width":40,"height":30},
              {"name":"Through","keycodes":[32],"dynamicX":"0","dynamicY":"100","width":40,"height":30,"passThruEnabled":true},
              {"name":"Solid","keycodes":[69],"dynamicX":"0","dynamicY":"200","width":40,"height":30}
            ],"mJoystickDataList":[
              {"dynamicX":"0","dynamicY":"300","width":100,"height":100,"forwardLock":true},
              {"dynamicX":"400","dynamicY":"300","width":100,"height":100}
            ]}
        """.trimIndent()
        val r = PojavLayoutImport.read(json, 1600f, 720f, 2f)
        assertEquals(listOf(ControlKeys.HIDE_CONTROLS), r.layout.buttons.first { it.label == "Hide" }.keys)
        assertTrue(r.layout.buttons.first { it.label == "Through" }.passThrough)
        assertFalse(r.layout.buttons.first { it.label == "Solid" }.passThrough)
        val sticks = r.layout.buttons.filter { it.kind == ControlKind.JOYSTICK }
        assertEquals(listOf(true, false), sticks.map { it.forwardLock })
    }

    @Test fun swipeableButtonsAndPickedColorsCarryOver() {
        val json = """
            {"version":8,"mControlDataList":[
              {"name":"W","keycodes":[87],"dynamicX":"0","dynamicY":"0","width":40,"height":40,"isSwipeable":true,"bgColor":-1},
              {"name":"Plain","keycodes":[69],"dynamicX":"0","dynamicY":"100","width":40,"height":40,"bgColor":1291845632},
              {"name":"Red","keycodes":[70],"dynamicX":"0","dynamicY":"200","width":40,"height":40,"bgColor":-3407872},
              {"name":"Clear","keycodes":[71],"dynamicX":"0","dynamicY":"300","width":40,"height":40,"bgColor":16711680}
            ]}
        """.trimIndent()
        val b = PojavLayoutImport.read(json, 1600f, 720f, 2f).layout.buttons.filter { it.label != null }.associateBy { it.label }
        assertTrue(b.getValue("W").swipeable)
        assertFalse(b.getValue("Plain").swipeable)
        assertEquals(0xFFFFFF, b.getValue("W").color)
        assertNull("Pojav's default translucent black keeps our grey", b.getValue("Plain").color)
        assertEquals(0xCC0000, b.getValue("Red").color)
        assertNull(b.getValue("Clear").color)
    }

    @Test fun anImportedColorGetsTheGlyphThatReadsBestOnIt() {
        val json = """
            {"version":8,"mControlDataList":[
              {"name":"White","keycodes":[87],"dynamicX":"0","dynamicY":"0","width":40,"height":40,"bgColor":-1},
              {"name":"Navy","keycodes":[69],"dynamicX":"0","dynamicY":"100","width":40,"height":40,"bgColor":-15724462},
              {"name":"Red","keycodes":[70],"dynamicX":"0","dynamicY":"200","width":40,"height":40,"bgColor":-3407872}
            ]}
        """.trimIndent()
        val b = PojavLayoutImport.read(json, 1600f, 720f, 2f).layout.buttons.filter { it.label != null }.associateBy { it.label }
        val white = BlockSkin.shades(b.getValue("White").color!!)
        val navy = BlockSkin.shades(b.getValue("Navy").color!!)
        assertTrue("dark glyph on white", BlockSkin.contrast(white.glyph, 0) < BlockSkin.contrast(white.glyph, 0xFFFFFF))
        assertTrue("light glyph on navy", BlockSkin.contrast(navy.glyph, 0) > BlockSkin.contrast(navy.glyph, 0xFFFFFF))
        for (name in listOf("White", "Navy", "Red")) {
            val s = BlockSkin.shades(b.getValue(name).color!!)
            assertTrue("$name readable", BlockSkin.contrast(s.face, s.glyph) >= 3f)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun otherJsonIsRejected() {
        PojavLayoutImport.read("""{"buttons": []}""", 100f, 100f, 1f)
    }
}
