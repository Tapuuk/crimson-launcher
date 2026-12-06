package com.phonelauncher.engine.controls

import android.app.Activity
import android.graphics.RectF
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The right-hand cluster where ControlsView draws it in game, against Bedrock's spots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
class BedrockClusterTest {
    private val ids = listOf("jump", "sprint", "sneak", "attack", "use")

    private fun cluster(w: Int, h: Int, guiOption: Int = 0, settings: ControlSettings = ControlSettings()): Map<String, RectF> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = ControlsView(activity, FakeSink())
        view.settings = settings
        activity.setContentView(view, ViewGroup.LayoutParams(w, h))
        view.layout(0, 0, w, h)
        view.guiScaleOption = guiOption
        view.setGrabbing(true)
        return ids.associateWith { id -> view.rectOf(view.layout.buttons.first { it.id == id }) }
    }

    private fun assertBedrock(r: Map<String, RectF>, w: Int, h: Int, at: String) {
        val cy = ids.map { r.getValue(it).centerY() }
        assertEquals("order top to bottom $at", cy.sorted(), cy)
        val (jump, sprint, sneak, attack, use) = ids.map { r.getValue(it) }
        assertEquals("sprint halfway between jump and sneak $at", (jump.centerY() + sneak.centerY()) / 2, sprint.centerY(), 2f)
        assertEquals("attack halfway between sneak and use $at", (sneak.centerY() + use.centerY()) / 2, attack.centerY(), 2f)
        for (o in listOf(sneak, use)) assertEquals("outer column $at", jump.centerX(), o.centerX(), 2f)
        assertEquals("inner column $at", sprint.centerX(), attack.centerX(), 2f)
        val defaults = DefaultLayout.layout.buttons.associateBy { it.id }
        val s = (h - use.bottom) / defaults.getValue("use").y
        for (id in ids) {
            val b = r.getValue(id)
            val d = defaults.getValue(id)
            assertEquals("$id from the bottom $at", d.y * s, h - b.bottom, 2f)
            assertEquals("$id from the right $at", d.x * s, w - b.right, 2f)
        }
    }

    @Test fun theClusterKeepsBedrocksOrderAndOffsetsOnEveryHeight() {
        for ((w, h) in listOf(889 to 400, 780 to 360, 960 to 600, 1333 to 600)) {
            for (gui in listOf(0, 2, 3, 4)) assertBedrock(cluster(w, h, gui), w, h, "at ${w}x$h dp, GUI scale $gui")
        }
    }

    @Test fun clearingTheScoreboardIsOptInAndMovesTheClusterAsOneBlock() {
        val (w, h) = 889 to 400
        val own = cluster(w, h)
        val moved = cluster(w, h, settings = ControlSettings(clusterClearsScoreboard = true))
        val dy = moved.getValue("jump").top - own.getValue("jump").top
        val dx = moved.getValue("jump").left - own.getValue("jump").left
        assertTrue("the cluster moved clear of the scoreboard", dy != 0f || dx != 0f)
        for (id in ids) {
            assertEquals("$id moved with the block", own.getValue(id).top + dy, moved.getValue(id).top, 0.5f)
            assertEquals("$id moved with the block", own.getValue(id).left + dx, moved.getValue(id).left, 0.5f)
        }
        val gui = Hotbar.guiScale(0, w, h)
        val board = HudRoom.scoreboard(w.toFloat(), h.toFloat(), gui)
        for (id in ids) {
            val r = moved.getValue(id)
            assertTrue("$id clear of the scoreboard", r.right <= board[0] || r.left >= board[2] || r.bottom <= board[1] || r.top >= board[3])
        }
    }
}
