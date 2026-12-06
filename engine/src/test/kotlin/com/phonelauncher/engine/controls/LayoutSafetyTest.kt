package com.phonelauncher.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pojav(button: String, scaledAt: String = "100") = """
        {"version":8,"scaledAt":$scaledAt,"mControlDataList":[
          {"name":"Ok","keycodes":[32],"dynamicX":"0","dynamicY":"0","width":50,"height":50},
          $button
        ],"mJoystickDataList":[],"mDrawerDataList":[]}
    """.trimIndent()

    private fun savesAndLoads(layout: ControlLayout) {
        val store = ControlLayoutStore(tmp.newFile())
        store.save(layout)
        assertEquals(layout, store.load())
    }

    @Test fun anInfiniteWidthIsSkippedAndTheLayoutStillSaves() {
        val r = PojavLayoutImport.read(pojav("""{"keycodes":[69],"dynamicX":"0","dynamicY":"0","width":1e39,"height":50}"""), 1600f, 720f, 2f)
        assertEquals(1, r.imported)
        assertEquals(1, r.skipped)
        savesAndLoads(r.layout)
    }

    @Test fun aNaNOpacityFallsBackToOpaque() {
        val r = PojavLayoutImport.read(pojav("""{"keycodes":[69],"dynamicX":"0","dynamicY":"0","width":50,"height":50,"opacity":"NaN"}"""), 1600f, 720f, 2f)
        assertEquals(2, r.imported)
        assertTrue(r.layout.buttons.all { it.opacity.isFinite() })
        savesAndLoads(r.layout)
    }

    @Test fun aTinyScaledAtDoesNotBlowUpSizes() {
        val r = PojavLayoutImport.read(pojav("""{"keycodes":[69],"dynamicX":"0","dynamicY":"0","width":50,"height":50}""", scaledAt = "1e-40"), 1600f, 720f, 2f)
        assertEquals(2, r.imported)
        assertTrue(r.layout.buttons.all { it.width in ControlsView.MIN_SIZE..ControlsView.MAX_SIZE })
        savesAndLoads(r.layout)
    }

    @Test fun ourOwnFormatIsNormalizedOnImportAndLoad() {
        val json = """
            {"version":1,"lookSpeed":40,"buttons":[
              {"id":"a","keys":[32],"width":5000,"height":10,"opacity":2},
              {"id":"a","keys":[69],"opacity":0}
            ]}
        """.trimIndent()
        val layout = ControlLayoutStore.decode(json)!!
        assertEquals(
            listOf("a", "a-2", "menu-shift", "controls", "controls-menus", "fps"),
            layout.buttons.map { it.id },
        )
        val a = layout.buttons[0]
        assertEquals(ControlsView.MAX_SIZE, a.width)
        assertEquals(ControlsView.MIN_SIZE, a.height)
        assertEquals(1f, a.opacity)
        assertEquals(0.1f, layout.buttons[1].opacity)
        assertEquals(3f, layout.lookSpeed)
        val file = tmp.newFile()
        file.writeText(json)
        assertEquals(layout, ControlLayoutStore(file).load())
    }

    @Test fun nonFiniteNumbersInOurFormatAreRejected() {
        assertTrue(runCatching { ControlLayoutStore.decode("""{"buttons":[{"id":"a","keys":[32],"width":1e39}]}""") }.isFailure)
        val file = tmp.newFile()
        file.writeText("""{"buttons":[{"id":"a","keys":[32],"opacity":"NaN"}]}""")
        assertEquals(DefaultLayout.layout, ControlLayoutStore(file).load())
    }

    @Test fun cancellingATouchNeverClicks() {
        val sink = FakeSink()
        val area = TouchArea(sink, slop = 10f, scrollStep = 20f)
        area.down(100f, 100f, 0)
        area.cancel()
        assertTrue(sink.take().isEmpty())
        area.down(100f, 100f, 1000)
        area.tick(1400)
        area.cancel()
        assertEquals(listOf("mouse 0 down", "mouse 0 up"), sink.take())
        sink.grabbing = false
        area.down(100f, 100f, 2000)
        area.cancel()
        assertEquals(listOf("to 100,100"), sink.take())
    }
}
