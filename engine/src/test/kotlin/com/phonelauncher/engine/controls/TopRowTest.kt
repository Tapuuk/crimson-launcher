package com.phonelauncher.engine.controls

import android.app.Activity
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ViewGroup
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The controls along the top edge: Bedrock's small top row in game, and the menu buttons clear of Minecraft's own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
class TopRowTest {
    private val row = listOf("camera", "chat", "pause", "controls")

    private fun view(w: Int, h: Int, inGame: Boolean, windowScale: Float = 1f): Pair<ControlsView, FakeSink> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sink = FakeSink(grabbing = inGame)
        val view = ControlsView(activity, sink)
        activity.setContentView(view, ViewGroup.LayoutParams(w, h))
        view.windowScale = windowScale
        view.layout(0, 0, w, h)
        view.setGrabbing(inGame)
        return view to sink
    }

    private fun ControlsView.rect(id: String): RectF = rectOf(layout.buttons.first { it.id == id })

    private fun tap(view: ControlsView, x: Float, y: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, y, 0)
            view.onTouchEvent(e)
            e.recycle()
        }
    }

    @Test fun theTopRowIsBedrocksSizeOnPhoneScreens() {
        for ((w, h) in listOf(780 to 360, 889 to 400, 914 to 411)) {
            val (v, _) = view(w, h, inGame = true)
            val r = row.map { v.rect(it) }
            for ((id, b) in row.zip(r)) {
                assertEquals("$id height at ${w}x$h", 0.07f, b.height() / h, 0.0055f)
                assertEquals("$id centre y at ${w}x$h", 0.043f, b.centerY() / h, 0.006f)
            }
            for (i in 1 until r.size) assertEquals("pitch at ${w}x$h", 0.0755f, (r[i].centerX() - r[i - 1].centerX()) / h, 0.0055f)
        }
    }

    @Test fun aSmallTopButtonStillTakesA48DpTouchAndItsOwnEdge() {
        val (v, sink) = view(889, 400, inGame = true)
        val camera = v.rect("camera")
        sink.take()
        tap(v, camera.right - 1f, camera.centerY())
        assertEquals("the edge of perspective is perspective, not chat", listOf("key ${K.GLFW_KEY_F5} down", "key ${K.GLFW_KEY_F5} up"), sink.take())
        tap(v, camera.centerX(), camera.centerY() + 23f)
        assertEquals("23 dp below its centre is still perspective", listOf("key ${K.GLFW_KEY_F5} down", "key ${K.GLFW_KEY_F5} up"), sink.take())
    }

    /** Minecraft's tab bar on Create World, its widest row along the top: centred, 28 GUI px short of 400 or the window. */
    private fun tabBar(w: Int, h: Int, windowScale: Float): RectF {
        val ww = (w * windowScale).toInt()
        val wh = (h * windowScale).toInt()
        val gui = Hotbar.guiScale(0, ww, wh)
        val bar = (minOf(400, ww / gui) - 28) * gui
        return RectF((ww - bar) / 2f / windowScale, 0f, (ww + bar) / 2f / windowScale, 24f * gui / windowScale)
    }

    @Test fun inMenusTheTopRightControlsLeaveMinecraftsTopRowClear() {
        for ((size, scale) in listOf((640 to 360) to 2.625f, (640 to 360) to 3f, (914 to 411) to 2.625f, (1024 to 768) to 2f, (800 to 600) to 1f)) {
            val (w, h) = size
            val (v, _) = view(w, h, inGame = false, windowScale = scale)
            val bar = tabBar(w, h, scale)
            val shown = v.layout.buttons.filter { it.showInMenus && it.kind != ControlKind.OVERLAY && v.visible(it) }
            assertTrue("the controls menu stays reachable at ${w}x$h", shown.any { ControlKeys.MENU in it.keys })
            for (b in shown) {
                val r = v.rectOf(b)
                assertTrue("${b.id} clear of Minecraft's top row at ${w}x$h x$scale: $r vs $bar", !RectF.intersects(r, bar))
                assertTrue("${b.id} on screen at ${w}x$h", r.left >= 0 && r.right <= w && r.top >= 0)
            }
            val topRight = shown.filter { it.alignX == Align.END && it.alignY == Align.START }
            val xs = topRight.sortedBy { it.x }.map { v.rectOf(it).centerX() }
            assertEquals("the menu buttons keep their order at ${w}x$h", xs.sortedDescending(), xs)
        }
    }

    @Test fun inMenusWithRoomAllThreeStay() {
        val (v, _) = view(914, 411, inGame = false, windowScale = 2.625f)
        for (id in listOf("controls-menus", "keyboard", "back")) assertTrue("$id shows", v.visible(v.layout.buttons.first { it.id == id }))
    }
}
