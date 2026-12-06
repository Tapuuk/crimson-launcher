package com.phonelauncher.engine.controls

import android.app.Activity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.phonelauncher.engine.game.ControllerPanel
import com.phonelauncher.engine.game.PadTextKeyboard
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.lwjgl.glfw.CallbackBridge
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Verifies touchpad scrolling, menu shortcuts, stuck-click guards, and editor undo/redo/reset-changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi", shadows = [ShadowCallbackBridge::class], instrumentedPackages = ["org.lwjgl.glfw"])
class ControlsFixAndEditorTest {
    private fun makeControls(): Triple<Activity, GameControls, FakeSink> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sink = FakeSink(grabbing = true)
        val controls = GameControls(activity, gameDir = null, windowScale = 1f, sink = sink)
        controls.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(914, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(411, android.view.View.MeasureSpec.EXACTLY),
        )
        controls.layout(0, 0, 914, 411)
        controls.view.setGrabbing(true)
        return Triple(activity, controls, sink)
    }

    @Test fun twoFingerMidpointScrollsLikeATouchpadWithoutClicking() {
        val sink = FakeSink(grabbing = false)
        val area = TouchArea(sink, slop = 10f, scrollStep = 20f)
        area.down(200f, 300f, 0)
        area.secondDown(320f)
        sink.take()

        area.scrollMove(260f, 280f) // midpoint moved by -40
        assertEquals(listOf("scroll -1", "scroll -1"), sink.take())

        area.secondUp()
        area.up(100)
        assertTrue("lifting fingers after scrolling never clicks", sink.take().isEmpty())
    }

    @Test fun defaultLayoutAndMigrationsKeepOnlyShiftShortcutInMenus() {
        val shift = DefaultLayout.layout.buttons.first { it.id == "menu-shift" }
        assertFalse(shift.showInGame)
        assertTrue(shift.showInMenus)
        assertTrue(shift.toggle)
        assertEquals("Shift", shift.label)
        assertEquals(listOf(K.GLFW_KEY_LEFT_SHIFT.toInt()), shift.keys)
        for (removed in listOf("menu-ctrl", "menu-drop", "menu-offhand", "menu-pick")) {
            assertFalse("$removed removed", DefaultLayout.layout.buttons.any { it.id == removed })
        }

        val v5 = ControlLayoutStore.decode("""{"version":5,"buttons":[{"id":"move","kind":"JOYSTICK","width":120,"height":120}]}""")!!
        assertEquals(ControlLayout.VERSION, v5.version)
        assertTrue("v5 migrates menu-shift", v5.buttons.any { it.id == "menu-shift" })
        for (removed in listOf("menu-ctrl", "menu-drop", "menu-offhand", "menu-pick")) {
            assertFalse("v5 has no $removed", v5.buttons.any { it.id == removed })
        }

        val v6 = ControlLayoutStore.decode(
            """{"version":6,"buttons":[
                {"id":"move","kind":"JOYSTICK","width":120,"height":120},
                {"id":"menu-shift","keys":[340],"alignX":"START","alignY":"END","x":10,"y":158,"width":34,"height":34,"toggle":true,"showInGame":false,"showInMenus":true,"clearsHud":false},
                {"id":"menu-ctrl","keys":[341],"showInGame":false,"showInMenus":true},
                {"id":"menu-drop","keys":[81],"showInGame":false,"showInMenus":true},
                {"id":"menu-offhand","keys":[70],"showInGame":false,"showInMenus":true},
                {"id":"menu-pick","keys":[-6],"showInGame":false,"showInMenus":true}
            ]}""".trimIndent(),
        )!!
        assertEquals(ControlLayout.VERSION, v6.version)
        val upgradedShift = v6.buttons.first { it.id == "menu-shift" }
        assertEquals("Shift", upgradedShift.label)
        assertEquals(64f, upgradedShift.width)
        assertEquals(44f, upgradedShift.height)
        for (removed in listOf("menu-ctrl", "menu-drop", "menu-offhand", "menu-pick")) {
            assertFalse("v6 strips $removed", v6.buttons.any { it.id == removed })
        }
    }

    @Test fun inGameUiLoadsMinecraftFontSafelyForControlsAndChips() {
        val (activity, controls, _) = makeControls()
        val font = minecraftTypeface(activity)
        controls.startEditing()
        val chips = (0 until (controls.getChildAt(2) as android.view.ViewGroup).childCount)
        assertTrue("typeface loaded", font != null)
        assertTrue("toolbar populated", chips.count() > 0)
    }

    @Test fun switchingToMenusReleasesHeldAttackClickSoItNeverSticks() {
        val (_, controls, sink) = makeControls()
        val view = controls.view
        val attack = view.rectOf(view.layout.buttons.first { it.id == "attack" })
        sink.take()

        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, attack.centerX(), attack.centerY(), 0)
        view.onTouchEvent(down)
        down.recycle()
        assertEquals(listOf("mouse 0 down"), sink.take())

        // Opening an inventory while holding attack releases the mouse button immediately.
        view.setGrabbing(false)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun editorUndoRedoAndResetChangesRestoreLayouts() {
        val (_, controls, _) = makeControls()
        controls.startEditing()
        val initial = controls.view.layout
        val jump = initial.buttons.first { it.id == "jump" }
        val r = controls.view.rectOf(jump)

        // Simulate dragging jump to a new spot.
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0)
        val move = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, r.centerX() - 40f, r.centerY() - 20f, 0)
        val up = MotionEvent.obtain(0, 20, MotionEvent.ACTION_UP, r.centerX() - 40f, r.centerY() - 20f, 0)
        controls.view.onTouchEvent(down)
        controls.view.onTouchEvent(move)
        controls.view.onTouchEvent(up)
        down.recycle(); move.recycle(); up.recycle()

        val afterDrag = controls.view.layout
        assertTrue("drag moved jump", afterDrag != initial)

        controls.undoEdit()
        assertEquals(initial, controls.view.layout)

        controls.redoEdit()
        assertEquals(afterDrag, controls.view.layout)

        // Reset changes returns to the snapshot from when editing started, and can itself be undone.
        controls.resetChanges()
        assertEquals(initial, controls.view.layout)

        controls.undoEdit()
        assertEquals(afterDrag, controls.view.layout)
    }

    @Test fun openingEditorFromSideMenuDoesNotPulsePausedToggleKeys() {
        val (_, controls, sink) = makeControls()
        val view = controls.view
        val sprint = view.rectOf(view.layout.buttons.first { it.id == "sprint" })
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, sprint.centerX(), sprint.centerY(), 0)
        val up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, sprint.centerX(), sprint.centerY(), 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle(); up.recycle()
        assertEquals(listOf("key ${K.GLFW_KEY_LEFT_CONTROL.toInt()} down"), sink.take())

        controls.showSideMenu()
        assertEquals(listOf("key ${K.GLFW_KEY_LEFT_CONTROL.toInt()} up"), sink.take())

        // Tapping Edit controls closes the menu and starts editing without re-pressing Ctrl first.
        val editLabel = controls.context.getString(com.phonelauncher.engine.R.string.controls_edit)
        val editRow = findTextParent(controls, editLabel)
        assertTrue("edit controls row present", editRow != null)
        editRow!!.performClick()
        assertTrue("editor active", controls.view.editing)
        assertEquals("paused toggle is not pulsed when entering editor", emptyList<String>(), sink.take())
    }

    @Test fun savingANewLayoutKeepsTheGamePausedWithTheLayoutsSheetOpen() {
        val (_, controls, _) = makeControls()
        controls.showSideMenu()
        assertTrue(controls.paused)
        val ctx = controls.context
        findTextParent(controls, ctx.getString(com.phonelauncher.engine.R.string.menu_layout))!!.performClick()
        assertTrue(controls.paused)
        findTextParent(controls, ctx.getString(com.phonelauncher.engine.R.string.controls_layout_save_new))!!.performClick()
        assertTrue("still paused after saving a new layout", controls.paused)
        assertTrue("layouts sheet is open again", findTextParent(controls, ctx.getString(com.phonelauncher.engine.R.string.controls_layout_save_new)) != null)
    }

    @Test fun focusLossAndReturnRestoresTogglesOnlyWhenNoOverlayIsOpen() {
        val (activity, controls, sink) = makeControls()
        val ctrl = "key ${K.GLFW_KEY_LEFT_CONTROL.toInt()}"
        val view = controls.view
        val sprint = view.rectOf(view.layout.buttons.first { it.id == "sprint" })

        fun tapAt(x: Float, y: Float) {
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
            val up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, x, y, 0)
            view.onTouchEvent(down)
            view.onTouchEvent(up)
            down.recycle(); up.recycle()
        }

        tapAt(sprint.centerX(), sprint.centerY())
        assertEquals(listOf("$ctrl down"), sink.take())

        // Focus loss releases Ctrl; regaining focus with no overlay re-presses it.
        controls.onWindowFocusChanged(false)
        assertEquals(listOf("$ctrl up"), sink.take())
        controls.onWindowFocusChanged(true)
        assertEquals(listOf("$ctrl down"), sink.take())

        // Side menu open: focus regained must keep toggles up until the menu closes.
        controls.showSideMenu()
        assertEquals(listOf("$ctrl up"), sink.take())
        controls.onWindowFocusChanged(false)
        controls.onWindowFocusChanged(true)
        assertEquals(emptyList<String>(), sink.take())
        assertTrue(controls.back())
        assertEquals(listOf("$ctrl down"), sink.take())

        // Controller panel open: focus regained must keep toggles up.
        val controlsWithPanel = GameControls(activity, gameDir = activity.filesDir, windowScale = 1f, sink = sink, instanceId = "inst")
        controlsWithPanel.measure(
            View.MeasureSpec.makeMeasureSpec(914, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
        )
        controlsWithPanel.layout(0, 0, 914, 411)
        controlsWithPanel.view.setGrabbing(true)
        controlsWithPanel.controllerPanel = ControllerPanel { a, _, _, _ ->
            object : ControllerPanel.Handle {
                override val view: View = View(a)
                override fun back() = false
                override fun close() {}
            }
        }
        val sprint2 = controlsWithPanel.view.rectOf(controlsWithPanel.view.layout.buttons.first { it.id == "sprint" })
        val d2 = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, sprint2.centerX(), sprint2.centerY(), 0)
        val u2 = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, sprint2.centerX(), sprint2.centerY(), 0)
        controlsWithPanel.view.onTouchEvent(d2)
        controlsWithPanel.view.onTouchEvent(u2)
        d2.recycle(); u2.recycle()
        assertEquals(listOf("$ctrl down"), sink.take())

        controlsWithPanel.showSideMenu()
        sink.take()
        findTextParent(controlsWithPanel, activity.getString(com.phonelauncher.engine.R.string.menu_controller))!!.performClick()
        assertTrue(controlsWithPanel.panelOpen)
        controlsWithPanel.onWindowFocusChanged(false)
        controlsWithPanel.onWindowFocusChanged(true)
        assertEquals(emptyList<String>(), sink.take())
        assertTrue(controlsWithPanel.back())
        assertEquals(listOf("$ctrl down"), sink.take())

        // Controls editor open: focus regained must not re-press toggles.
        controls.startEditing()
        assertEquals(listOf("$ctrl up"), sink.take())
        controls.onWindowFocusChanged(false)
        controls.onWindowFocusChanged(true)
        assertEquals(emptyList<String>(), sink.take())
        assertTrue(controls.back())

        // Pad keyboard open on a menu screen with menu-shift toggled on: focus regained keeps shift up.
        val shift = "key ${K.GLFW_KEY_LEFT_SHIFT.toInt()}"
        controls.padTextKeyboard = PadTextKeyboard { a, _, _ ->
            object : PadTextKeyboard.Handle {
                override val view: View = View(a)
                override fun key(event: KeyEvent) {}
                override fun close() {}
            }
        }
        sink.grabbing = false
        view.setGrabbing(false)
        sink.take()
        val menuShift = view.rectOf(view.layout.buttons.first { it.id == "menu-shift" })
        tapAt(menuShift.centerX(), menuShift.centerY())
        assertEquals(listOf("$shift down"), sink.take())
        // R3 opens the pad keyboard when not grabbing.
        val r3Down = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_THUMBR, 0, 0, 1, 0, 0, InputDevice.SOURCE_GAMEPAD)
        val r3Up = KeyEvent(0, 10, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_THUMBR, 0, 0, 1, 0, 0, InputDevice.SOURCE_GAMEPAD)
        assertTrue(controls.onKey(r3Down))
        assertTrue(controls.onKey(r3Up))
        assertTrue(controls.padKeyboardOpen)
        assertEquals(listOf("$shift up"), sink.take())
        controls.onWindowFocusChanged(false)
        controls.onWindowFocusChanged(true)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun keyboardOffsetMapsTouchAndMouseToScaledGameCoordinates() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val oldScale = CallbackBridge.scaleFactor
        try {
            CallbackBridge.scaleFactor = 0.5f
            CallbackBridge.mouseX = 0f
            CallbackBridge.mouseY = 0f
            val controls = GameControls(activity, gameDir = null, windowScale = 0.5f, sink = BridgeInput)
            controls.measure(
                View.MeasureSpec.makeMeasureSpec(914, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
            )
            controls.layout(0, 0, 914, 411)
            controls.view.setGrabbing(false)

            val k = 180
            val screenY = 120f
            controls.setKeyboardOffset(k)

            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 400f, screenY, 0)
            val up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, 400f, screenY, 0)
            controls.view.onTouchEvent(down)
            controls.view.onTouchEvent(up)
            down.recycle(); up.recycle()
            assertEquals((screenY + k) * 0.5f, CallbackBridge.mouseY, 0.01f)

            val mouse = MotionEvent.obtain(0, 20, MotionEvent.ACTION_HOVER_MOVE, 300f, 100f, 0).apply {
                source = InputDevice.SOURCE_MOUSE
            }
            controls.onGeneric(mouse)
            mouse.recycle()
            assertEquals((100f + k) * 0.5f, CallbackBridge.mouseY, 0.01f)

            controls.setKeyboardOffset(0)
            val resetDown = MotionEvent.obtain(0, 30, MotionEvent.ACTION_DOWN, 400f, screenY, 0)
            val resetUp = MotionEvent.obtain(0, 40, MotionEvent.ACTION_UP, 400f, screenY, 0)
            controls.view.onTouchEvent(resetDown)
            controls.view.onTouchEvent(resetUp)
            resetDown.recycle(); resetUp.recycle()
            assertEquals(screenY * 0.5f, CallbackBridge.mouseY, 0.01f)
        } finally {
            CallbackBridge.scaleFactor = oldScale
        }
    }

    private fun findTextParent(root: android.view.View, text: String): android.view.View? {
        if (root is android.widget.TextView && root.text?.toString() == text) return root.parent as? android.view.View
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextParent(root.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }
}
