package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchAreaTest {
    private val sink = FakeSink()
    private val area = TouchArea(sink, slop = 10f, scrollStep = 30f, longPressMs = 300)

    @Test fun inTheWorldATapUsesOrPlaces() {
        area.down(100f, 100f, 0)
        area.move(104f, 102f, 50)
        area.up(120)
        assertEquals(listOf("mouse 1 down", "mouse 1 up"), sink.take())
    }

    @Test fun inTheWorldHoldingStillBreaksUntilLetGo() {
        area.down(100f, 100f, 0)
        area.tick(299)
        assertEquals(emptyList<String>(), sink.take())
        area.tick(300)
        assertEquals(listOf("mouse 0 down"), sink.take())
        area.move(130f, 100f, 400)
        area.up(500)
        assertEquals(listOf("by 30,0", "mouse 0 up"), sink.take())
    }

    @Test fun inTheWorldDraggingTurnsTheCameraAtLookSpeed() {
        area.lookSpeed = 2f
        area.down(100f, 100f, 0)
        area.move(105f, 100f, 10)
        area.move(120f, 90f, 20)
        area.move(130f, 90f, 30)
        area.tick(400)
        area.up(500)
        assertEquals(listOf("by 40,-20", "by 20,0"), sink.take())
    }

    @Test fun onAScreenATapClicksWhereTheFingerIs() {
        sink.grabbing = false
        area.down(200f, 50f, 0)
        area.up(100)
        assertEquals(listOf("to 200,50", "mouse 0 down", "mouse 0 up"), sink.take())
    }

    @Test fun onAScreenDraggingHoldsTheLeftButton() {
        sink.grabbing = false
        area.down(200f, 50f, 0)
        area.move(260f, 50f, 50)
        area.move(300f, 80f, 80)
        area.up(120)
        assertEquals(listOf("to 200,50", "mouse 0 down", "to 260,50", "to 300,80", "mouse 0 up"), sink.take())
    }

    @Test fun onAScreenHoldingStillRightClicks() {
        sink.grabbing = false
        area.down(200f, 50f, 0)
        area.tick(350)
        area.up(400)
        assertEquals(listOf("to 200,50", "mouse 1 down", "mouse 1 up"), sink.take())
    }

    @Test fun onAScreenASecondFingerScrolls() {
        sink.grabbing = false
        area.down(200f, 200f, 0)
        area.secondDown(300f)
        area.secondMove(335f)
        area.secondMove(250f)
        area.up(400)
        assertEquals(listOf("to 200,200", "scroll 1", "scroll -1", "scroll -1"), sink.take())
    }

    @Test fun theModeIsFixedWhenTheFingerLands() {
        area.down(100f, 100f, 0)
        sink.grabbing = false
        area.up(50)
        assertEquals(listOf("mouse 1 down", "mouse 1 up"), sink.take())
    }

    @Test fun yOffsetShiftsDirectTouchCursorY() {
        sink.grabbing = false
        area.yOffset = 300f
        area.down(200f, 50f, 0)
        area.move(260f, 80f, 50)
        area.up(120)
        assertEquals(listOf("to 200,350", "mouse 0 down", "to 260,380", "mouse 0 up"), sink.take())
    }

    @Test fun yOffsetShiftsMouseModeCursorWithoutMovingVisibleCursorBounds() {
        sink.grabbing = false
        area.mouseMode = true
        area.setBounds(1000f, 400f)
        area.yOffset = 300f
        area.down(100f, 100f, 0)
        area.move(150f, 120f, 50)
        area.up(120)
        assertEquals(220f, area.cursorY, 0.01f)
        assertEquals(listOf("to 500,500", "to 550,520"), sink.take())

        area.down(150f, 120f, 200)
        area.up(250)
        assertEquals(listOf("to 550,520", "mouse 0 down", "mouse 0 up"), sink.take())
    }
}
