package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ControlLayoutTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun savedLayoutReadsBackTheSame() {
        val store = ControlLayoutStore(File(tmp.root, "controls/layout.json"))
        val edited = DefaultLayout.layout.copy(
            lookSpeed = 1.6f,
            hidden = true,
            buttons = DefaultLayout.layout.buttons.map { if (it.id == "jump") it.copy(opacity = 0.3f, toggle = true, x = 80f) else it },
        )
        store.save(edited)
        assertEquals(edited, store.load())
    }

    @Test fun missingOrBrokenFileReadsAsDefault() {
        val file = File(tmp.root, "layout.json")
        assertEquals(DefaultLayout.layout, ControlLayoutStore(file).load())
        file.writeText("{ not json")
        assertEquals(DefaultLayout.layout, ControlLayoutStore(file).load())
        file.writeText("""{"version": 99, "buttons": [{"id": "a"}]}""")
        assertEquals(DefaultLayout.layout, ControlLayoutStore(file).load())
    }

    @Test fun unknownFieldsAreIgnored() {
        val layout = ControlLayoutStore.decode("""{"version":1,"later":true,"buttons":[{"id":"a","keys":[32],"glow":3}]}""")!!
        assertEquals(listOf(32), layout.buttons.first { it.id == "a" }.keys)
    }

    @Test fun defaultLayoutHasTheControlsMenuAndUniqueIds() {
        val ids = DefaultLayout.layout.buttons.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(DefaultLayout.layout.buttons.any { ControlKeys.MENU in it.keys && it.showInGame })
        assertTrue(DefaultLayout.layout.buttons.any { ControlKeys.MENU in it.keys && it.showInMenus })
        assertEquals(1, DefaultLayout.layout.buttons.count { it.kind == ControlKind.JOYSTICK })
    }

    @Test fun anchoredPositionFollowsTheScreenEdge() {
        val jump = DefaultLayout.layout.buttons.first { it.id == "jump" }
        val d = 2f
        // 42 dp from the right edge and 213 dp from the bottom, on two screen sizes.
        assertEquals(1000f - 54 * d - 42 * d, jump.left(1000f, d), 0.01f)
        assertEquals(2000f - 54 * d - 42 * d, jump.left(2000f, d), 0.01f)
        assertEquals(600f - 54 * d - 213 * d, jump.top(600f, d), 0.01f)
    }

    @Test fun movingPicksTheNearestAnchorAndKeepsThePosition() {
        val b = ControlButton("b", listOf(32), width = 50f, height = 40f)
        val d = 2.5f
        val w = 2000f
        val h = 900f
        for ((l, t) in listOf(10f to 10f, 950f to 430f, 1880f to 790f, 400f to 800f)) {
            val m = b.movedTo(l, t, w, h, d)
            assertEquals(l, m.left(w, d), 0.01f)
            assertEquals(t, m.top(h, d), 0.01f)
        }
        assertEquals(Align.START, b.movedTo(10f, 10f, w, h, d).alignX)
        assertEquals(Align.CENTER, b.movedTo(950f, 430f, w, h, d).alignX)
        assertEquals(Align.END, b.movedTo(1880f, 790f, w, h, d).alignX)
        assertEquals(Align.END, b.movedTo(1880f, 790f, w, h, d).alignY)
    }

    @Test fun theControlsButtonForEachStateIsTheOneShownThere() {
        assertEquals("controls", DefaultLayout.layout.menuButton(inGame = true)?.id)
        assertEquals("controls-menus", DefaultLayout.layout.menuButton(inGame = false)?.id)
    }

    @Test fun showInSkipsAChoiceThatLeavesNoControlsButton() {
        val l = DefaultLayout.layout
        val menus = l.buttons.first { it.id == "controls-menus" }
        val both = l.nextShowIn(menus)!!
        assertTrue(both.showInGame && both.showInMenus)
        val withBoth = l.copy(buttons = l.buttons.map { if (it.id == both.id) both else it })
        val next = withBoth.nextShowIn(both)!!
        assertTrue("game only would leave menus without one", !next.showInGame && next.showInMenus)
        val one = l.copy(buttons = l.buttons.filterNot { it.id == "controls" }.map { if (it.id == both.id) both else it })
        assertEquals("the only one shows in both and stays so", null, one.nextShowIn(both))
        val keyboard = l.buttons.first { it.id == "keyboard" }
        assertEquals("other buttons cycle freely", true, l.nextShowIn(keyboard)?.let { it.showInGame && it.showInMenus })
    }
}
