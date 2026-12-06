package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BedrockLayoutTest {
    private class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val cx get() = (l + r) / 2f
        val cy get() = (t + b) / 2f
        fun overlaps(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    }

    private val inGame = DefaultLayout.layout.buttons.filter { it.showInGame && !it.hotbar && it.kind != ControlKind.OVERLAY }
    private val fpsSpot = DefaultLayout.layout.buttons.single { it.kind == ControlKind.OVERLAY }

    private fun box(b: ControlButton, w: Float, h: Float, d: Float, s: Float = 1f): Box {
        val c = b.copy(x = b.x * s, y = b.y * s, width = b.width * s, height = b.height * s)
        val l = c.left(w, d)
        val t = c.top(h, d)
        return Box(l, t, l + c.width * d, t + c.height * d)
    }

    /** Where ControlsView puts a control attached to the hotbar. */
    private fun besideBar(b: ControlButton, w: Float, h: Float, d: Float): Box {
        val gui = Hotbar.guiScale(0, w.toInt(), h.toInt())
        val e = Hotbar.beside(Hotbar.bounds(w.toInt(), h.toInt(), gui), gui, b.x * d)
        return Box(e[0], e[1], e[2], e[3])
    }

    /** Phones in landscape: 20:9 at 400 dp tall, 19.5:9 at 360 dp, 21:9 at 411 dp, and a small 20:9 at 308 dp. */
    private val screens = listOf(Triple(2400f, 1080f, 2.7f), Triple(1560f, 720f, 2f), Triple(2520f, 1080f, 2.625f), Triple(1600f, 720f, 2.34f))

    @Test fun theRightClusterKeepsBedrocksColumnsAndOrder() {
        val (w, h, d) = screens[0]
        // Centre y / H and distance of the centre from the right edge in H, measured on Bedrock 1.21.50 (ref-5).
        val bedrock = mapOf(
            "jump" to (0.401f to 0.176f), "sprint" to (0.498f to 0.410f), "sneak" to (0.599f to 0.176f),
            "attack" to (0.693f to 0.410f), "use" to (0.791f to 0.176f),
        )
        for ((id, want) in bedrock) {
            val b = box(DefaultLayout.layout.buttons.first { it.id == id }, w, h, d)
            assertEquals("$id y", want.first, b.cy / h, 0.015f)
            assertEquals("$id right", want.second, (w - b.cx) / h, 0.025f)
            assertEquals("$id size", 0.134f, (b.r - b.l) / h, 0.01f)
        }
        val order = listOf("jump", "sprint", "sneak", "attack", "use").map { id -> box(DefaultLayout.layout.buttons.first { it.id == id }, w, h, d).cy }
        assertEquals(order.sorted(), order)
        val stick = box(DefaultLayout.layout.buttons.first { it.kind == ControlKind.JOYSTICK }, w, h, d)
        assertEquals(0.33f, stick.cx / h, 0.02f)
        assertEquals(0.62f, stick.cy / h, 0.04f)
        assertEquals(0.30f, (stick.r - stick.l) / h, 0.02f)
    }

    @Test fun nothingCoversTheCrosshairTheHotbarTheFpsOverlayOrAnotherControl() {
        for ((w, h, d) in screens) for (scale in listOf(1f, 0.8f, 1.5f, 2f, 2.5f)) {
            val s = DefaultLayout.layout.fitScale(scale, w / d, h / d)
            val boxes = inGame.map { it.id to box(it, w, h, d, s) } +
                DefaultLayout.layout.buttons.filter { it.hotbar }.map { it.id to besideBar(it, w, h, d) }
            val crosshair = Box(w / 2 - 0.08f * h, h / 2 - 0.08f * h, w / 2 + 0.08f * h, h / 2 + 0.08f * h)
            val e = Hotbar.bounds(w.toInt(), h.toInt(), Hotbar.guiScale(0, w.toInt(), h.toInt()))
            // The hotbar with the hearts, hunger and XP above it.
            val hud = Box(e[0], e[1] - (e[3] - e[1]) * 1.8f, e[2], e[3])
            // The overlay's spot, grown by 40 dp across and 10 dp down for a wider graph or a longer memory line.
            val spot = box(fpsSpot, w, h, d)
            val fps = Box(spot.l, spot.t, spot.r + 40 * d, spot.b + 10 * d)
            val at = "at ${w}x$h, scale $scale"
            for ((id, b) in boxes) {
                assertFalse("$id on the crosshair $at", b.overlaps(crosshair))
                if (id != "inventory") assertFalse("$id on the hotbar $at", b.overlaps(hud))
                // A player who makes the buttons bigger can move the overlay in the editor.
                if (scale == 1f) assertFalse("$id on the FPS overlay $at", b.overlaps(fps))
                // A control can end exactly on the edge when fitScale caps the scale, so float rounding is allowed.
                assertTrue("$id on screen $at", b.l >= -0.5f && b.t >= -0.5f && b.r <= w + 0.5f && b.b <= h + 0.5f)
                for ((other, o) in boxes) if (other < id) assertFalse("$id overlaps $other $at", b.overlaps(o))
            }
        }
    }

    /** In-game controls where ControlsView draws them, after those that clear the HUD moved out of its way. */
    private fun inGameBoxes(w: Float, h: Float, d: Float, scale: Float, moveCluster: Boolean = false): Map<String, Box> {
        val shown = DefaultLayout.layout.buttons.filter { it.showInGame }
        val area = floatArrayOf(0f, 0f, w, h)
        val ownAt = { s: Float -> { b: ControlButton ->
            val box = when {
                b.hotbar -> besideBar(b, w, h, d)
                b.kind == ControlKind.OVERLAY -> box(b, w, h, d)
                else -> box(b, w, h, d, s)
            }
            floatArrayOf(box.l, box.t, box.r, box.b)
        } }
        val s = HudRoom.fit(DefaultLayout.layout.fitScale(scale, w / d, h / d)) { HudRoom.forControls(shown, ownAt(it), w.toInt(), h.toInt(), 0, 1f, area, 4 * d, DefaultLayout.CLUSTER, moveCluster) != null }
        val own = ownAt(s)
        val placed = HudRoom.forControls(shown, own, w.toInt(), h.toInt(), 0, 1f, area, 4 * d, DefaultLayout.CLUSTER, moveCluster).orEmpty()
        return shown.filter { it.kind != ControlKind.OVERLAY }.associate { b ->
            val e = placed[b.id] ?: own(b)
            b.id to Box(e[0], e[1], e[2], e[3])
        }
    }

    /**
     * Phones from 16:9 to 20:9 and 16:10 to 4:3 tablets, from 320 to 1024 dp tall, at densities from 1.5 to 3.5,
     * plus screens a review found the first version of this layout failing on.
     */
    private val grid: List<Triple<Float, Float, Float>> = buildList {
        val shapes = listOf(16f / 9f to listOf(320f, 360f, 411f, 480f, 540f), 2f to listOf(320f, 360f, 411f, 480f, 540f),
            20f / 9f to listOf(320f, 360f, 411f, 480f, 540f), 1.6f to listOf(480f, 533f, 600f, 800f), 4f / 3f to listOf(600f, 768f, 810f, 1024f))
        for ((ratio, heights) in shapes) for (dp in heights) for (d in listOf(1.5f, 2f, 2.25f, 2.625f, 3f, 3.5f)) {
            val h = Math.round(dp * d).toFloat()
            add(Triple(Math.round(h * ratio).toFloat(), h, d))
        }
        addAll(listOf(Triple(2400f, 1080f, 2f), Triple(1280f, 800f, 1.5f), Triple(2000f, 1200f, 2f), Triple(1280f, 720f, 1.5f),
            Triple(1280f, 720f, 2f), Triple(1280f, 720f, 2.25f)))
        addAll(screens)
    }

    /**
     * Java draws its scoreboard at the middle of the right edge and its toasts at the top right, in GUI pixels at the
     * GUI scale. Toasts and the scoreboard stay clear of everything but the right-hand cluster, which keeps its shape; moving clear puts no control on another, on the crosshair, the hotbar or off the screen. With
     * the cluster's setting on, the cluster clears the scoreboard too wherever it can still keep its shape.
     */
    @Test fun theScoreboardAndToastsStayClear() {
        val wrong = ArrayList<String>()
        var cleared = 0
        var screens = 0
        for ((w, h, d) in grid) for (scale in listOf(0.75f, 1f, 1.5f)) for (moveCluster in listOf(false, true)) {
            val gui = Hotbar.guiScale(0, w.toInt(), h.toInt())
            val toast = HudRoom.toast(w, h, gui).let { Box(it[0], it[1], it[2], it[3]) }
            val scoreboard = HudRoom.scoreboard(w, h, gui).let { Box(it[0], it[1], it[2], it[3]) }
            val crosshair = Box(w / 2 - 0.08f * h, h / 2 - 0.08f * h, w / 2 + 0.08f * h, h / 2 + 0.08f * h)
            val e = Hotbar.bounds(w.toInt(), h.toInt(), gui)
            val hud = Box(e[0], e[1] - (e[3] - e[1]) * 1.8f, e[2], e[3])
            val boxes = inGameBoxes(w, h, d, scale, moveCluster)
            val where = "${w.toInt()}x${h.toInt()}@$d scale $scale${if (moveCluster) " clearing" else ""}"
            for ((id, b) in boxes) {
                val at = "$id at $where"
                if (id !in DefaultLayout.CLUSTER && b.overlaps(toast)) wrong += "$at under a toast"
                if (id !in DefaultLayout.CLUSTER && b.overlaps(scoreboard)) wrong += "$at on the scoreboard"
                if (b.overlaps(crosshair)) wrong += "$at on the crosshair"
                if (id != "inventory" && b.overlaps(hud)) wrong += "$at on the hotbar"
                if (b.l < -0.5f || b.t < -0.5f || b.r > w + 0.5f || b.b > h + 0.5f) wrong += "$at off screen"
                for ((other, o) in boxes) if (other < id && b.overlaps(o)) wrong += "$at on $other"
            }
            val c = listOf("jump", "sprint", "sneak", "attack", "use").map { boxes.getValue(it) }
            if (abs((c[0].cy + c[2].cy) / 2 - c[1].cy) > d || abs((c[2].cy + c[4].cy) / 2 - c[3].cy) > d) wrong += "cluster lost its zig-zag at $where"
            if (moveCluster) { screens++; if (c.none { it.overlaps(scoreboard) }) cleared++ }
        }
        assertTrue("${wrong.size} problems:\n" + wrong.take(60).joinToString("\n"), wrong.isEmpty())
        assertTrue("the setting clears the scoreboard on $cleared of $screens screens", cleared * 2 > screens)
    }

    @Test fun controlsStayOnBedrocksSpotsWhereNothingIsInTheWay() {
        // An 800 dp tall 16:10 tablet: the scoreboard sits above jump, and the inventory button ends left of the column.
        val boxes = inGameBoxes(2560f, 1600f, 2f, 1f)
        for (b in DefaultLayout.layout.buttons.filter { it.showInGame && !it.hotbar && it.kind != ControlKind.OVERLAY }) {
            val own = box(b, 2560f, 1600f, 2f)
            val got = boxes.getValue(b.id)
            assertEquals("${b.id} left", own.l, got.l, 0.5f)
            assertEquals("${b.id} top", own.t, got.t, 0.5f)
        }
    }

    @Test fun byDefaultTheClusterStaysOnBedrocksSpotsOverAScoreboard() {
        // 2400x1080 at 2: 540 dp tall, so Bedrock's jump sits on a GUI scale 4 scoreboard.
        val boxes = inGameBoxes(2400f, 1080f, 2f, 1f)
        for (id in DefaultLayout.CLUSTER + listOf("move", "camera", "chat", "pause")) {
            val own = box(DefaultLayout.layout.buttons.first { it.id == id }, 2400f, 1080f, 2f)
            assertEquals("$id stays", own.t, boxes.getValue(id).t, 0.5f)
            assertEquals("$id stays", own.l, boxes.getValue(id).l, 0.5f)
        }
    }

    @Test fun withTheSettingOnTheClusterMovesAsOneBlock() {
        val boxes = inGameBoxes(2400f, 1080f, 2f, 1f, moveCluster = true)
        val jump = box(DefaultLayout.layout.buttons.first { it.id == "jump" }, 2400f, 1080f, 2f)
        val dy = boxes.getValue("jump").t - jump.t
        assertTrue("the cluster moves", dy != 0f)
        for (id in DefaultLayout.CLUSTER) {
            val own = box(DefaultLayout.layout.buttons.first { it.id == id }, 2400f, 1080f, 2f)
            assertEquals("$id moves with the block", own.t + dy, boxes.getValue(id).t, 0.5f)
            assertEquals("$id stays in its column", own.l, boxes.getValue(id).l, 0.5f)
        }
    }

    @Test fun menuControlsLeaveEachOtherAndTheOverlayRoom() {
        for ((w, h, d) in screens) {
            val inMenus = DefaultLayout.layout.buttons.filter { it.showInMenus }
            val boxes = inMenus.map { it.id to box(it, w, h, d) }
            for ((id, b) in boxes) for ((other, o) in boxes) if (other < id) assertFalse("$id overlaps $other at ${w}x$h", b.overlaps(o))
            assertTrue("a back button in menus", inMenus.any { K.GLFW_KEY_ESCAPE.toInt() in it.keys })
        }
    }

    @Test fun controlsShrinkOnShortScreensAndBigScalesStopWhereTheyFit() {
        assertEquals(1f, DefaultLayout.layout.fitScale(1f, 889f, 400f))
        assertEquals(308f / 360f, DefaultLayout.layout.fitScale(1f, 684f, 308f), 0.001f)
        assertTrue("2x is held back so the right column fits 360 dp", DefaultLayout.layout.fitScale(2f, 780f, 360f) < 1.4f)
    }

    @Test fun theButtonSetIsBedrocksPlusTheLaunchersOwn() {
        val keys = DefaultLayout.layout.buttons.associate { it.id to it.keys }
        assertEquals(listOf(ControlKeys.MOUSE_LEFT), keys["attack"])
        assertEquals(listOf(ControlKeys.MOUSE_RIGHT), keys["use"])
        val b = DefaultLayout.layout.buttons.associateBy { it.id }
        assertTrue("sneak toggles like Bedrock's default", b.getValue("sneak").toggle)
        assertTrue(b.getValue("inventory").hotbar)
        assertTrue("sprint toggles", b.getValue("sprint").toggle)
        assertFalse(b.getValue("move").forwardLock)
        assertTrue(listOf("jump", "sneak", "attack", "use").all { b.getValue(it).passThrough })
        assertTrue(b.getValue("keyboard").showInMenus && !b.getValue("keyboard").showInGame)
        assertEquals(DefaultLayout.layout, DefaultLayout.layout.normalized())
    }

    @Test fun glyphsStayOnWholePixels() {
        assertEquals(7f, BlockSkin.texel(148f))
        assertEquals(1f, BlockSkin.texel(12f))
        val g = PixelGlyph("##.#", "....", "####")
        assertEquals(4, g.columns)
        assertEquals(3, g.rowCount)
        assertEquals(listOf(listOf(0, 0, 2), listOf(0, 3, 4), listOf(2, 0, 4)), g.runs.map { it.toList() })
        assertEquals(3f, g.cell(13f))
        for (glyph in listOf(BlockSkin.Glyphs.JUMP, BlockSkin.Glyphs.ATTACK, BlockSkin.Glyphs.USE, BlockSkin.Glyphs.KEYBOARD)) {
            assertTrue(glyph.columns <= 12 && glyph.rowCount <= 12)
        }
    }
}
