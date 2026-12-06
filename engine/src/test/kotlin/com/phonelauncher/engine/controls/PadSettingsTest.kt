package com.phonelauncher.engine.controls

import android.view.KeyEvent
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PadSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store() = PadSettingsStore.inFiles(tmp.root.resolve("files"), tmp.root.resolve("instance"))

    @Test fun lazyStoreResolvesItsFoldersOnFirstUse() {
        var resolved = 0
        val s = PadSettingsStore.inFiles({ resolved++; tmp.root.resolve("files") }, { resolved++; tmp.root.resolve("instance") })
        assertEquals(0, resolved)
        s.setGlobal(s.global().copy(lookSpeed = 2f))
        assertEquals(2f, s.effective().lookSpeed)
        assertEquals(2, resolved)
    }

    @Test fun anInstanceUsesTheGlobalSettingsUntilItTurnsOnItsOwn() {
        val global = PadSettings(lookSpeed = 2f)
        val own = PadSettings(invertY = true)
        assertEquals(global, PadSettingsStore.resolve(global, null))
        assertEquals(global, PadSettingsStore.resolve(global, InstancePad(own = false, pad = own)))
        assertEquals(own, PadSettingsStore.resolve(global, InstancePad(own = true, pad = own)))
    }

    @Test fun globalAndInstanceSettingsAreSavedApart() {
        val s = store()
        s.setGlobal(PadSettings(swapSticks = true))
        assertEquals(PadSettings(swapSticks = true), s.effective())
        s.setInstance(InstancePad(own = true, pad = PadSettings(lookSpeed = 0.5f)))
        assertEquals(PadSettings(lookSpeed = 0.5f), store().effective())
        assertEquals(PadSettings(swapSticks = true), store().global())
        s.setInstance(InstancePad(own = false, pad = PadSettings(lookSpeed = 0.5f)))
        assertEquals("turning it off keeps the instance's values", 0.5f, store().instance()!!.pad.lookSpeed)
        assertEquals(PadSettings(swapSticks = true), store().effective())
    }

    @Test fun savingTheGlobalPadKeepsTheOtherControlSettings() {
        val controls = ControlSettingsStore.inFiles(tmp.root.resolve("files"))
        controls.save(ControlSettings(longPressMs = 700))
        store().setGlobal(PadSettings(invertY = true))
        assertEquals(700, controls.load().longPressMs)
        assertTrue(controls.load().pad.invertY)
    }

    @Test fun withoutAnInstanceThereIsNoOwnCopy() {
        val s = PadSettingsStore.inFiles(tmp.root, null)
        assertEquals(null, s.instance())
        s.setInstance(InstancePad(own = true))
        assertEquals(PadSettings(), s.effective())
    }

    @Test fun savesTellListenersUntilTheyStop() {
        var calls = 0
        val handle = PadSettingsStore.listen { calls++ }
        store().setGlobal(PadSettings())
        store().setInstance(InstancePad())
        handle.close()
        store().setGlobal(PadSettings())
        assertEquals(2, calls)
    }

    @Test fun anUnreadableInstanceFileFallsBackToTheGlobalSettings() {
        tmp.root.resolve("instance").mkdirs()
        tmp.root.resolve("instance/${PadSettingsStore.INSTANCE_FILE}").writeText("{not json")
        assertFalse(store().instance()!!.own)
    }

    @Test fun badValuesAreClamped() {
        val p = PadSettings(lookSpeed = 10f, leftDeadzone = 0f, rightDeadzone = 5f).clamped()
        assertEquals(PadSettings.MAX_SPEED, p.lookSpeed)
        assertEquals(PadSettings.MIN_DEADZONE, p.leftDeadzone)
        assertEquals(PadSettings.MAX_DEADZONE, p.rightDeadzone)
    }

    @Test fun remappingABackToItsDefaultDropsTheEntry() {
        val a = KeyEvent.KEYCODE_BUTTON_A
        val p = PadSettings().withWorld(a, K.GLFW_KEY_E.toInt()).withMenu(a, ControlKeys.MOUSE_RIGHT)
        assertEquals(K.GLFW_KEY_E.toInt(), p.world(a))
        assertEquals(ControlKeys.MOUSE_RIGHT, p.menu(a))
        val back = p.withWorld(a, Gamepad.worldButton(a)).withMenu(a, Gamepad.menuButton(a))
        assertTrue(back.worldMap.isEmpty() && back.menuMap.isEmpty())
    }
}
