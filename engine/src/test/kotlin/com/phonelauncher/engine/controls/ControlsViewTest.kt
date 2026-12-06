package com.phonelauncher.engine.controls

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControlsViewTest {
    private val sink = FakeSink()
    private lateinit var view: ControlsView
    private val ctrl = "key ${K.GLFW_KEY_LEFT_CONTROL.toInt()}"
    private val shift = "key ${K.GLFW_KEY_LEFT_SHIFT.toInt()}"
    private val q = "key ${K.GLFW_KEY_Q.toInt()}"
    private val slot1 = "key ${K.GLFW_KEY_1.toInt()}"

    @Before fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = ControlsView(activity, sink)
        activity.setContentView(view, ViewGroup.LayoutParams(W, H))
        view.layout(0, 0, W, H)
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "sprint") it.copy(toggle = false) else it })
        view.setGrabbing(true)
        idle()
        sink.take()
    }

    private fun sprintToggles() {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "sprint") it.copy(toggle = true) else it })
    }

    @Test fun theDefaultSprintButtonToggles() {
        assertTrue(DefaultLayout.layout.buttons.first { it.id == "sprint" }.toggle)
    }

    @Test fun sprintStaysOnThroughReleasingEveryHeldInputAndLosingFocus() {
        sprintToggles()
        tap("sprint")
        assertEquals(listOf("$ctrl down"), sink.take())
        view.releaseAll(keepToggles = true)
        assertEquals("releasing while paused does not re-press while paused", listOf("$ctrl up"), sink.take())
        view.resumeToggles()
        assertEquals("resuming restores the toggle", listOf("$ctrl down"), sink.take())
        view.setGrabbing(false)
        view.setGrabbing(true)
        assertEquals(listOf("$ctrl up", "$ctrl down"), sink.take())
        tap("sprint")
        assertEquals("a second tap turns it off", listOf("$ctrl up"), sink.take())
    }

    @Test fun theDefaultSprintButtonIsPassThrough() {
        assertTrue(DefaultLayout.layout.buttons.first { it.id == "sprint" }.passThrough)
    }

    @Test fun theJoystickNeverPressesCtrlHoweverFarItIsPushed() {
        val (x, y) = center("move")
        val r = view.rectOf(view.layout.buttons.first { it.id == "move" }).width() / 2f
        touch(MotionEvent.ACTION_DOWN, x, y - r * 0.8f)
        touch(MotionEvent.ACTION_MOVE, x, y - r * 3f)
        touch(MotionEvent.ACTION_UP, x, y - r * 3f)
        assertTrue(sink.take().none { it == "$ctrl down" })
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, x, y, 0)
        view.onTouchEvent(e)
        e.recycle()
    }

    private fun center(id: String) = view.rectOf(view.layout.buttons.first { it.id == id }).let { it.centerX() to it.centerY() }

    private fun tap(id: String) {
        val (x, y) = center(id)
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_UP, x, y)
    }

    /** The middle of hotbar slot 1 in view pixels. */
    private fun slot(): Pair<Float, Float> {
        val e = Hotbar.bounds(W, H, Hotbar.guiScale(0, W, H))
        return e[0] + (e[3] - e[1]) / 2f to (e[1] + e[3]) / 2f
    }

    @Test fun aDragFromAPassThroughButtonTurnsTheCameraOncePastTheSlop() {
        val (x, y) = center("jump")
        touch(MotionEvent.ACTION_DOWN, x, y)
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE.toInt()} down"), sink.take())
        touch(MotionEvent.ACTION_MOVE, x + 3, y)
        assertEquals("inside the slop nothing turns", emptyList<String>(), sink.take())
        touch(MotionEvent.ACTION_MOVE, x + 80, y)
        touch(MotionEvent.ACTION_MOVE, x + 120, y + 10)
        val turns = sink.take()
        assertEquals(listOf("by 40,10"), turns)
        touch(MotionEvent.ACTION_UP, x + 120, y + 10)
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE.toInt()} up"), sink.take())
    }

    @Test fun aDragFromAnOrdinaryButtonDoesNotTurn() {
        val (x, y) = center("chat")
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, x + 80, y)
        touch(MotionEvent.ACTION_MOVE, x + 120, y)
        assertEquals(listOf("key ${K.GLFW_KEY_T.toInt()} down"), sink.take())
    }

    @Test fun specialButtonsFireOnActionUpInsideButtonOnly() {
        val fired = mutableListOf<Int>()
        view.onSpecial = { code, _ -> fired += code }
        val (x, y) = center("controls")
        touch(MotionEvent.ACTION_DOWN, x, y)
        assertTrue("does not fire on ACTION_DOWN", fired.isEmpty())
        touch(MotionEvent.ACTION_UP, x + 200f, y + 200f)
        assertTrue("does not fire when released outside", fired.isEmpty())
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_UP, x, y)
        assertEquals(listOf(ControlKeys.MENU), fired)
    }

    @Test fun holdingAHotbarSlotDropsOneItem() {
        val (x, y) = slot()
        touch(MotionEvent.ACTION_DOWN, x, y)
        assertEquals(listOf("$slot1 down", "$slot1 up"), sink.take())
        idle(view.settings.longPressMs * 2L + 50)
        assertEquals(listOf("$q down", "$q up"), sink.take())
    }

    @Test fun aDropWhileSprintIsHeldLetsGoOfCtrlSoOnlyOneItemDrops() {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "sprint") it.copy(toggle = true) else it })
        tap("sprint")
        assertEquals(listOf("$ctrl down"), sink.take())
        val (x, y) = slot()
        touch(MotionEvent.ACTION_DOWN, x, y)
        sink.take()
        idle(view.settings.longPressMs * 2L + 50)
        assertEquals(listOf("$ctrl up", "$q down", "$q up"), sink.take())
        idle(ControlsView.DROP_CTRL_GAP_MS / 2)
        assertEquals("Ctrl stays up until the game has handled the Q", emptyList<String>(), sink.take())
        idle(ControlsView.DROP_CTRL_GAP_MS)
        assertEquals(listOf("$ctrl down"), sink.take())
    }

    private fun twoFingers(action: Int, index: Int, a: Pair<Float, Float>, b: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2,
            arrayOf(MotionEvent.PointerProperties().apply { id = 0 }, MotionEvent.PointerProperties().apply { id = 1 }),
            arrayOf(MotionEvent.PointerCoords().apply { x = a.first; y = a.second }, MotionEvent.PointerCoords().apply { x = b.first; y = b.second }),
            0, 0, 1f, 1f, 0, 0, 0, 0)
        view.onTouchEvent(e)
        e.recycle()
    }

    @Test fun liftingTheSprintFingerDuringTheDropGapLeavesCtrlUp() {
        val sprint = center("sprint")
        touch(MotionEvent.ACTION_DOWN, sprint.first, sprint.second)
        val bar = slot()
        twoFingers(MotionEvent.ACTION_POINTER_DOWN, 1, sprint, bar)
        sink.take()
        idle(view.settings.longPressMs * 2L + 50)
        assertEquals(listOf("$ctrl up", "$q down", "$q up"), sink.take())
        twoFingers(MotionEvent.ACTION_POINTER_UP, 0, sprint, bar)
        sink.take()
        idle(ControlsView.DROP_CTRL_GAP_MS * 2)
        assertEquals("sprint was let go of, so Ctrl doesn't come back", emptyList<String>(), sink.take())
        touch(MotionEvent.ACTION_UP, bar.first, bar.second)
        assertEquals(emptyList<String>(), sink.take())
    }

    private fun swipeable(vararg ids: String) {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id in ids) it.copy(swipeable = true) else it })
    }

    @Test fun aFingerSwipesFromOneSwipeableButtonToTheNext() {
        swipeable("sprint", "jump")
        val (sx, sy) = center("sprint")
        val (jx, jy) = center("jump")
        touch(MotionEvent.ACTION_DOWN, sx, sy)
        assertEquals(listOf("$ctrl down"), sink.take())
        touch(MotionEvent.ACTION_MOVE, jx, jy)
        assertEquals(listOf("$ctrl up", "$space down"), sink.take())
        touch(MotionEvent.ACTION_MOVE, W / 2f, H / 2f)
        assertEquals("between buttons nothing is held", listOf("$space up"), sink.take())
        touch(MotionEvent.ACTION_MOVE, sx, sy)
        assertEquals(listOf("$ctrl down"), sink.take())
        touch(MotionEvent.ACTION_UP, sx, sy)
        assertEquals(listOf("$ctrl up"), sink.take())
    }

    @Test fun onlySwipeableButtonsTakeOverAFinger() {
        swipeable("jump")
        val (sx, sy) = center("sprint")
        val (jx, jy) = center("jump")
        touch(MotionEvent.ACTION_DOWN, sx, sy)
        touch(MotionEvent.ACTION_MOVE, jx, jy)
        assertEquals("sprint isn't swipeable, so it stays held", listOf("$ctrl down"), sink.take())
        touch(MotionEvent.ACTION_UP, jx, jy)
        assertEquals(listOf("$ctrl up"), sink.take())

        touch(MotionEvent.ACTION_DOWN, jx, jy)
        sink.take()
        touch(MotionEvent.ACTION_MOVE, sx, sy)
        assertEquals("leaving lets go but doesn't press a button that isn't swipeable", listOf("key ${K.GLFW_KEY_SPACE.toInt()} up"), sink.take())
        touch(MotionEvent.ACTION_UP, sx, sy)
        assertEquals(emptyList<String>(), sink.take())
    }

    private val space = "key ${K.GLFW_KEY_SPACE.toInt()}"

    @Test fun twoFingersOnOneSwipeableButtonHoldItUntilTheLastLifts() {
        swipeable("jump")
        val jump = center("jump")
        touch(MotionEvent.ACTION_DOWN, jump.first, jump.second)
        twoFingers(MotionEvent.ACTION_POINTER_DOWN, 1, jump, jump)
        assertEquals(listOf("$space down"), sink.take())
        twoFingers(MotionEvent.ACTION_POINTER_UP, 1, jump, jump)
        assertEquals("the other finger still holds it", emptyList<String>(), sink.take())
        touch(MotionEvent.ACTION_UP, jump.first, jump.second)
        assertEquals(listOf("$space up"), sink.take())
    }

    @Test fun aSwipeOffAButtonAnotherFingerHoldsKeepsItHeld() {
        swipeable("jump", "sprint")
        val jump = center("jump")
        val sprint = center("sprint")
        touch(MotionEvent.ACTION_DOWN, jump.first, jump.second)
        twoFingers(MotionEvent.ACTION_POINTER_DOWN, 1, jump, jump)
        sink.take()
        twoFingers(MotionEvent.ACTION_MOVE, 0, sprint, jump)
        assertEquals(listOf("$ctrl down"), sink.take())
        twoFingers(MotionEvent.ACTION_POINTER_UP, 1, sprint, jump)
        assertEquals(listOf("$space up"), sink.take())
        touch(MotionEvent.ACTION_UP, sprint.first, sprint.second)
        assertEquals(listOf("$ctrl up"), sink.take())
    }

    @Test fun aSecondFingerLiftingMidSwipeLeavesTheSwipeGoing() {
        swipeable("jump", "sprint")
        val jump = center("jump")
        val sprint = center("sprint")
        val game = W / 2f to H / 2f
        touch(MotionEvent.ACTION_DOWN, sprint.first, sprint.second)
        twoFingers(MotionEvent.ACTION_POINTER_DOWN, 1, sprint, game)
        sink.take()
        twoFingers(MotionEvent.ACTION_MOVE, 0, jump, game)
        assertEquals(listOf("$ctrl up", "$space down"), sink.take())
        twoFingers(MotionEvent.ACTION_POINTER_UP, 1, jump, game)
        sink.take()
        touch(MotionEvent.ACTION_MOVE, sprint.first, sprint.second)
        assertEquals(listOf("$space up", "$ctrl down"), sink.take())
        touch(MotionEvent.ACTION_UP, sprint.first, sprint.second)
        assertEquals(listOf("$ctrl up"), sink.take())
    }

    @Test fun aCancelMidSwipeLetsGoOfEverything() {
        swipeable("jump", "sprint")
        val jump = center("jump")
        val sprint = center("sprint")
        touch(MotionEvent.ACTION_DOWN, sprint.first, sprint.second)
        touch(MotionEvent.ACTION_MOVE, jump.first, jump.second)
        sink.take()
        touch(MotionEvent.ACTION_CANCEL, jump.first, jump.second)
        assertEquals(listOf("$space up"), sink.take())
        touch(MotionEvent.ACTION_DOWN, jump.first, jump.second)
        assertEquals("a new touch starts clean", listOf("$space down"), sink.take())
        touch(MotionEvent.ACTION_UP, jump.first, jump.second)
        assertEquals(listOf("$space up"), sink.take())
    }

    @Test fun aFingerThatSwipedOffAPassThroughButtonStopsTurningTheCamera() {
        swipeable("jump", "sprint")
        val (jx, jy) = center("jump")
        val (sx, sy) = center("sprint")
        touch(MotionEvent.ACTION_DOWN, jx, jy)
        touch(MotionEvent.ACTION_MOVE, sx, sy)
        sink.take()
        touch(MotionEvent.ACTION_MOVE, sx + 3, sy + 5)
        touch(MotionEvent.ACTION_MOVE, sx - 3, sy + 10)
        assertEquals("sprint isn't pass-through, so moving on it doesn't turn", emptyList<String>(), sink.take())
        touch(MotionEvent.ACTION_UP, sx - 3, sy + 10)
    }

    private val w = "key ${K.GLFW_KEY_W.toInt()}"

    /** Pushes the joystick past its top edge and lets go, which locks it walking forward. */
    private fun lockStick(inMenus: Boolean = false) {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "move") it.copy(forwardLock = true, showInMenus = inMenus) else it })
        val r = view.rectOf(view.layout.buttons.first { it.id == "move" })
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        touch(MotionEvent.ACTION_MOVE, r.centerX(), r.centerY() - r.width())
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY() - r.width())
        assertEquals(listOf("$w down"), sink.take())
    }

    @Test fun aSecondFingerLandingOnTheJoystickLeavesTheFirstInCharge() {
        val r = view.rectOf(view.layout.buttons.first { it.id == "move" })
        val up = r.centerX() to r.centerY() - r.width() / 4f
        val centre = r.centerX() to r.centerY()
        touch(MotionEvent.ACTION_DOWN, up.first, up.second)
        assertEquals(listOf("$w down"), sink.take())
        twoFingers(MotionEvent.ACTION_POINTER_DOWN, 1, up, centre)
        twoFingers(MotionEvent.ACTION_MOVE, 0, up, centre)
        twoFingers(MotionEvent.ACTION_POINTER_UP, 1, up, centre)
        assertEquals("the first finger still walks forward", emptyList<String>(), sink.take())
        touch(MotionEvent.ACTION_UP, up.first, up.second)
        assertEquals(listOf("$w up"), sink.take())
    }

    @Test fun pausingLetsGoOfALockedJoystick() {
        lockStick()
        view.releaseAll()
        assertEquals(listOf("$w up"), sink.take())
    }

    @Test fun aTapOnALockedJoystickUnlocksIt() {
        lockStick()
        val r = view.rectOf(view.layout.buttons.first { it.id == "move" })
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        assertEquals(listOf("$w up"), sink.take())
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY())
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun hidingTheControlsLetsGoOfALockedJoystick() {
        lockStick()
        view.layout = view.layout.copy(hidden = true)
        assertEquals(listOf("$w up"), sink.take())
    }

    @Test fun aMenuLetsGoOfALockedJoystickOnlyWhenItIsHiddenThere() {
        lockStick(inMenus = true)
        view.setGrabbing(false)
        assertEquals("the joystick shows in menus, so it can be tapped there", emptyList<String>(), sink.take())
        view.setGrabbing(true)
        view.releaseAll()
        sink.take()
        lockStick(inMenus = false)
        view.setGrabbing(false)
        assertEquals(listOf("$w up"), sink.take())
    }

    @Test fun slidingOffTheHotbarDoesNotDrop() {
        val (x, y) = slot()
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, x, y - H / 3f)
        sink.take()
        idle(view.settings.longPressMs * 2L + 50)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun hidingTheControlsLetsGoOfToggles() {
        tap("sneak")
        assertEquals(listOf("$shift down"), sink.take())
        view.layout = view.layout.copy(hidden = true)
        assertEquals(listOf("$shift up"), sink.take())
    }

    @Test fun releaseAllLetsGoOfTogglesAndHeldButtons() {
        tap("sneak")
        val (x, y) = center("jump")
        touch(MotionEvent.ACTION_DOWN, x, y)
        sink.take()
        view.releaseAll()
        assertEquals(setOf("$shift up", "key ${K.GLFW_KEY_SPACE.toInt()} up"), sink.take().toSet())
        tap("sneak")
        assertTrue("sneak starts over as off", sink.take().contains("$shift down"))
    }

    @Test fun aToggledSneakLetsGoOfShiftWhileAMenuIsOpenAndHoldsItAgainAfter() {
        tap("sneak")
        assertEquals(listOf("$shift down"), sink.take())
        view.setGrabbing(false)
        assertEquals("a held Shift turns every tap in the inventory into a shift-click", listOf("$shift up"), sink.take())
        view.setGrabbing(true)
        assertEquals(listOf("$shift down"), sink.take())
        tap("sneak")
        assertEquals(listOf("$shift up"), sink.take())
    }

    @Test fun aToggleShownInMenusStaysHeldThere() {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "sneak") it.copy(showInMenus = true) else it })
        tap("sneak")
        sink.take()
        view.setGrabbing(false)
        view.setGrabbing(true)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun releaseAllInAMenuDoesNotHoldAPausedToggleAgain() {
        tap("sneak")
        view.setGrabbing(false)
        view.releaseAll()
        sink.take()
        view.setGrabbing(true)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun menuShiftToggleReleasesWhenReturningToTheWorld() {
        view.setGrabbing(false)
        sink.take()
        tap("menu-shift")
        assertEquals(listOf("$shift down"), sink.take())

        // Closing the menu clears the menu-only Shift toggle so the player does not stick sneaking in game.
        view.setGrabbing(true)
        assertEquals(listOf("$shift up"), sink.take())

        // Re-opening a menu starts with Shift off, and resuming toggles in-game never re-presses it.
        view.setGrabbing(false)
        assertEquals(emptyList<String>(), sink.take())
        view.setGrabbing(true)
        view.releaseAll(keepToggles = true)
        view.resumeToggles()
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun menuShiftDoesNotRePressWhenSideMenuClosesInGame() {
        view.setGrabbing(false)
        sink.take()
        tap("menu-shift")
        sink.take()
        view.releaseAll(keepToggles = true)
        assertEquals(listOf("$shift up"), sink.take())
        view.resumeToggles()
        assertEquals("still in menus so menu-shift resumes", listOf("$shift down"), sink.take())
        view.setGrabbing(true)
        assertEquals("leaving menus releases menu-shift", listOf("$shift up"), sink.take())
    }

    @Test fun hiddenControlsShowOnlyTheControlsButtonOfTheCurrentState() {
        val pressed = ArrayList<String>()
        view.onSpecial = { code, _ -> if (code == ControlKeys.MENU) pressed += "menu" }
        view.layout = view.layout.copy(hidden = true)
        val (mx, my) = center("controls-menus")
        touch(MotionEvent.ACTION_DOWN, mx, my)
        touch(MotionEvent.ACTION_UP, mx, my)
        assertEquals("the menus' controls button isn't there in game", emptyList<String>(), pressed)
        tap("controls")
        assertEquals(listOf("menu"), pressed)
        view.setGrabbing(false)
        pressed.clear()
        val (gx, gy) = center("controls")
        touch(MotionEvent.ACTION_DOWN, gx, gy)
        touch(MotionEvent.ACTION_UP, gx, gy)
        assertEquals("the game's controls button isn't there in menus", emptyList<String>(), pressed)
        tap("controls-menus")
        assertEquals(listOf("menu"), pressed)
    }

    @Test fun aLayoutThatLostItsLastControlsButtonGetsOneBack() {
        view.layout = view.layout.copy(buttons = view.layout.buttons.map { if (it.id == "controls") it.copy(keys = listOf(K.GLFW_KEY_E.toInt())) else it })
        assertTrue(view.layout.reachesMenu)
        view.layout = view.layout.copy(buttons = view.layout.buttons.filterNot { ControlKeys.MENU in it.keys })
        assertTrue(view.layout.reachesMenu)
    }

    @Test fun withTheSettingOnTheRightColumnLeavesTheScoreboardAndToastsReadable() {
        view.settings = ControlSettings(clusterClearsScoreboard = true)
        val gui = Hotbar.guiScale(0, W, H)
        val hud = listOf(HudRoom.toast(W.toFloat(), H.toFloat(), gui), HudRoom.scoreboard(W.toFloat(), H.toFloat(), gui))
        for (b in view.layout.buttons.filter { it.showInGame && it.kind != ControlKind.OVERLAY }) {
            val r = view.rectOf(b)
            for (e in hud) assertTrue("${b.id} at $r covers ${e.toList()}", r.right <= e[0] || r.left >= e[2] || r.bottom <= e[1] || r.top >= e[3])
        }
    }

    @Test fun movingAControlInTheEditorKeepsItWhereThePlayerPutIt() {
        view.editing = true
        val (x, y) = center("jump")
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, x - 200, y + 40)
        touch(MotionEvent.ACTION_UP, x - 200, y + 40)
        val jump = view.layout.buttons.first { it.id == "jump" }
        assertTrue("moved", center("jump").first < x - 150)
        assertTrue("it no longer moves out of the HUD's way", !jump.clearsHud)
    }

    @Test fun tappingOffAPausedToggleClearsPausedAndNeverSticksHeldInput() {
        sprintToggles()
        tap("sprint")
        assertEquals(listOf("$ctrl down"), sink.take())

        view.releaseAll(keepToggles = true)
        assertEquals(listOf("$ctrl up"), sink.take())

        // Tapping sprint off while paused leaves the key up and clears it from paused.
        tap("sprint")
        assertEquals(emptyList<String>(), sink.take())

        view.resumeToggles()
        assertEquals("a resumed pass must not re-press a toggle tapped off while paused", emptyList<String>(), sink.take())

        tap("sprint")
        assertEquals("toggling back on presses once", listOf("$ctrl down"), sink.take())
        tap("sprint")
        assertEquals("toggling back off releases cleanly with refcount 0", listOf("$ctrl up"), sink.take())
    }

    @Test fun yOffsetShiftsScreenTouchesAndResetsWhenCleared() {
        sink.grabbing = false
        view.setGrabbing(false)
        sink.take()
        view.yOffset = 300f
        touch(MotionEvent.ACTION_DOWN, W / 2f, 200f)
        touch(MotionEvent.ACTION_UP, W / 2f, 200f)
        assertEquals(listOf("to ${W / 2},500", "mouse 0 down", "mouse 0 up"), sink.take())

        view.yOffset = 0f
        touch(MotionEvent.ACTION_DOWN, W / 2f, 200f)
        touch(MotionEvent.ACTION_UP, W / 2f, 200f)
        assertEquals(listOf("to ${W / 2},200", "mouse 0 down", "mouse 0 up"), sink.take())
    }

    @Test fun hotbarTapWorksWhileShortenedAndShiftedByKeyboardOffset() {
        val k = 300
        view.layout(0, 0, W, H - k)
        view.yOffset = k.toFloat()
        val (x, unshiftedY) = slot()
        val shiftedY = unshiftedY - k
        touch(MotionEvent.ACTION_DOWN, x, shiftedY)
        touch(MotionEvent.ACTION_UP, x, shiftedY)
        assertEquals(listOf("$slot1 down", "$slot1 up"), sink.take())
    }

    private companion object {
        const val W = 2400
        const val H = 1080
    }
}
