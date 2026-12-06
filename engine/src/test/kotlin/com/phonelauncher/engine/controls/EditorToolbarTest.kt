package com.phonelauncher.engine.controls

import android.app.Activity
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.phonelauncher.engine.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w640dp-h360dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorToolbarTest {
    private fun ViewGroup.all(): Sequence<View> = (0 until childCount).asSequence().flatMap { i ->
        val c = getChildAt(i)
        sequenceOf(c) + ((c as? ViewGroup)?.all() ?: emptySequence())
    }

    private fun lay(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun toolbar(controls: GameControls): ViewGroup = controls.getChildAt(2) as ViewGroup

    private fun assertTopCentered(bar: View, containerW: Int) {
        assertEquals("sits at top margin", 12, bar.top)
        assertTrue("centered horizontally (left=${bar.left}, right=${bar.right}, w=$containerW)", abs((bar.left + bar.right) - containerW) <= 2)
    }

    /** A 360 x 640 dp phone held sideways: every chip of a selected joystick stays on screen without scrolling. */
    @Test fun aSmallScreenCanReachDeleteAndDoneForASelectedJoystick() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        lay(controls, 640, 360)
        controls.view.setGrabbing(true)
        controls.startEditing()
        val r = controls.view.rectOf(controls.view.layout.buttons.first { it.id == "move" })
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, r.centerX(), r.centerY(), 0)
            controls.view.onTouchEvent(e)
            e.recycle()
        }
        assertEquals("move", controls.view.selected?.id)
        lay(controls, 640, 360)
        assertTrue("no HorizontalScrollView", controls.all().filterIsInstance<HorizontalScrollView>().none())
        val bar = toolbar(controls)
        assertTrue("toolbar fits inside width", bar.width <= 640)
        assertTopCentered(bar, 640)
        for (label in listOf(R.string.controls_delete, R.string.controls_done)) {
            val chip = controls.all().first { it is TextView && it.text == activity.getString(label) }
            val seen = Rect()
            assertTrue("${(chip as TextView).text} is on screen", chip.getGlobalVisibleRect(seen))
            assertEquals("${chip.text} is wholly on screen", chip.width, seen.width())
            assertTrue(seen.right <= 640)
            assertTrue(seen.bottom <= 360)
            assertTrue("touch target >= 48dp tall", chip.height >= 48)
        }
    }

    /** A toolbar that fits still consumes taps inside its pill bounds so tapping between chips doesn't deselect. */
    @Test fun aToolbarThatFitsConsumesTapsInsideItsPillBounds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        lay(controls, 640, 360)
        controls.startEditing()
        lay(controls, 640, 360)
        val bar = toolbar(controls)
        assertTrue("fits", bar.width <= controls.width)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 2f, bar.height / 2f, 0)
        assertTrue(bar.dispatchTouchEvent(down))
        down.recycle()
    }

    @Test fun toolbarAlwaysStaysTopCenteredScalesToOneRowFirstAndWrapsOnlyPastFloors() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var disallowRequested = false
        val parent = object : FrameLayout(activity) {
            override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                if (disallowIntercept) disallowRequested = true
                super.requestDisallowInterceptTouchEvent(disallowIntercept)
            }
        }
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        parent.addView(controls, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        lay(parent, 640, 360)
        controls.view.setGrabbing(true)
        controls.startEditing()
        lay(parent, 640, 360)

        // Nothing selected on 640dp: scales proportionally to fit on one single row.
        val bar = toolbar(controls)
        assertTopCentered(bar, 640)
        val unselectedRows = (0 until bar.childCount).map { bar.getChildAt(it) }.groupBy { it.top }
        assertEquals("unselected toolbar scales to fit one row on 640dp", 1, unselectedRows.size)
        val singleRowSeek = bar.all().filterIsInstance<SeekBar>().first()
        assertTrue("scaled slider stays >= 120dp: ${singleRowSeek.width}", singleRowSeek.width >= 120)

        // Selecting a control near the top edge still keeps the toolbar top-centered (no bottom-gravity flip).
        val camera = controls.view.rectOf(controls.view.layout.buttons.first { it.id == "camera" })
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, camera.centerX(), camera.centerY(), 0)
            controls.view.onTouchEvent(e)
            e.recycle()
        }
        lay(parent, 640, 360)
        assertTopCentered(bar, 640)

        // On a narrow 440dp width where even floor sizes don't fit on one row, it wraps onto a second centered row.
        lay(parent, 440, 360)
        assertTopCentered(bar, 440)
        val rows = (0 until bar.childCount).map { bar.getChildAt(it) }.groupBy { it.top }
        assertTrue("wraps onto multiple rows past floors", rows.size >= 2)
        val contentW = bar.width - bar.paddingLeft - bar.paddingRight
        for (row in rows.values) {
            val leftGap = row.minOf { it.left } - bar.paddingLeft
            val rightGap = bar.paddingLeft + contentW - row.maxOf { it.right }
            assertTrue("row centered (left=$leftGap, right=$rightGap)", abs(leftGap - rightGap) <= 4)
        }
        for (i in 0 until bar.childCount) {
            assertTrue("touch target >= 48dp tall", bar.getChildAt(i).height >= 48)
        }
        for (tv in bar.all().filterIsInstance<TextView>()) {
            assertTrue("text size >= 12sp: ${tv.textSize}", tv.textSize >= 12f - 0.01f)
        }

        val seekBar = bar.all().filterIsInstance<SeekBar>().first()
        assertTrue("slider floor >= 120dp: ${seekBar.width}", seekBar.width >= 120)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, seekBar.width / 2f, seekBar.height / 2f, 0)
        seekBar.dispatchTouchEvent(down)
        down.recycle()
        assertTrue("slider disallows parent touch intercept on ACTION_DOWN", disallowRequested)
    }

    /** A camera cutout on one side keeps the bar centered on the screen, clear of the cutout on both sides. */
    @Test fun aSideCutoutKeepsTheBarScreenCenteredAndInsideItsBounds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        lay(controls, 640, 360)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(80, 0, 0, 0))
            .build()
        controls.view.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
        controls.view.setGrabbing(true)
        controls.startEditing()
        lay(controls, 640, 360)
        val r = controls.view.rectOf(controls.view.layout.buttons.first { it.id == "move" })
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, r.centerX(), r.centerY(), 0)
            controls.view.onTouchEvent(e)
            e.recycle()
        }
        lay(controls, 640, 360)
        val bar = toolbar(controls)
        assertTopCentered(bar, 640)
        assertTrue("clear of the cutout: left=${bar.left}", bar.left >= 92)
        assertTrue("same inset on the right: right=${bar.right}", bar.right <= 640 - 92)
        for (i in 0 until bar.childCount) {
            assertTrue("item $i inside the bar", bar.getChildAt(i).right <= bar.width - bar.paddingRight)
        }
    }

    @Test fun hideToolbarToggleCollapsesTopCenteredFreesAreaAndResetsWhenEditingStops() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        lay(controls, 640, 360)
        controls.view.setGrabbing(true)
        controls.startEditing()
        lay(controls, 640, 360)

        val bar = toolbar(controls)
        val hideDesc = activity.getString(R.string.controls_toolbar_hide)
        val showDesc = activity.getString(R.string.controls_toolbar_show)
        val expandedLeft = bar.left
        val expandedTop = bar.top
        val expandedRight = bar.right
        val expandedBottom = bar.bottom

        val hideBtn = bar.getChildAt(0)
        assertEquals(hideDesc, hideBtn.contentDescription)
        assertTrue("expanded toolbar has multiple items", bar.childCount > 1)

        hideBtn.performClick()
        lay(controls, 640, 360)

        assertEquals(1, bar.childCount)
        val showBtn = bar.getChildAt(0)
        assertEquals(showDesc, showBtn.contentDescription)
        assertEquals(48, bar.width)
        assertEquals(48, bar.height)
        assertTopCentered(bar, 640)

        // Selecting a control while hidden keeps the toolbar hidden and top-centered.
        val jump = controls.view.rectOf(controls.view.layout.buttons.first { it.id == "jump" })
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, jump.centerX(), jump.centerY(), 0)
            controls.view.onTouchEvent(e)
            e.recycle()
        }
        lay(controls, 640, 360)
        assertEquals("still hidden after selecting control", 1, bar.childCount)
        assertEquals(showDesc, bar.getChildAt(0).contentDescription)
        assertTopCentered(bar, 640)

        // Freed area outside the collapsed button passes touches to ControlsView for dragging.
        val freeX = (expandedRight - 20).toFloat().coerceAtLeast(bar.right + 20f)
        val freeY = ((expandedTop + expandedBottom) / 2).toFloat()
        assertTrue("target point was inside expanded bar", freeX >= expandedLeft && freeX <= expandedRight)
        val dragStart = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, jump.centerX(), jump.centerY(), 0)
        val dragToBarArea = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, freeX, freeY, 0)
        val dragEnd = MotionEvent.obtain(0, 20, MotionEvent.ACTION_UP, freeX, freeY, 0)
        controls.dispatchTouchEvent(dragStart)
        controls.dispatchTouchEvent(dragToBarArea)
        controls.dispatchTouchEvent(dragEnd)
        dragStart.recycle(); dragToBarArea.recycle(); dragEnd.recycle()
        val movedJump = controls.view.rectOf(controls.view.layout.buttons.first { it.id == "jump" })
        assertTrue("control dragged into freed toolbar area", abs(movedJump.centerY() - freeY) < 40f)

        // Tapping again shows the toolbar contents.
        bar.getChildAt(0).performClick()
        lay(controls, 640, 360)
        assertTrue("expanded again", bar.childCount > 1)
        assertEquals(hideDesc, bar.getChildAt(0).contentDescription)

        // Hiding, exiting editing, and re-entering resets to visible.
        bar.getChildAt(0).performClick()
        lay(controls, 640, 360)
        assertEquals(1, bar.childCount)
        bar.getChildAt(0).performClick() // expand to tap Done
        lay(controls, 640, 360)
        val done = controls.all().firstOrNull { it is TextView && it.text == activity.getString(R.string.controls_done) }
        assertNotNull(done)
        done!!.performClick()
        assertFalse(controls.view.editing)

        controls.startEditing()
        lay(controls, 640, 360)
        assertTrue("toolbar starts visible on new editing session", bar.childCount > 1)
    }
}
