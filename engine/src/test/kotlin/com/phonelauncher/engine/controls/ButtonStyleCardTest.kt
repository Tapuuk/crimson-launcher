package com.phonelauncher.engine.controls

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.phonelauncher.engine.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ButtonStyleCardTest {
    private fun ViewGroup.all(): Sequence<View> = (0 until childCount).asSequence().flatMap { i ->
        val c = getChildAt(i)
        sequenceOf(c) + ((c as? ViewGroup)?.all() ?: emptySequence())
    }

    private fun ViewGroup.byText(text: String) = all().first { it is TextView && it.text.toString() == text }

    /** The row holding a label, which is what takes the click. */
    private fun ViewGroup.rowOf(text: String) = byText(text).parent as View

    @Test fun theCardOffersOnlyTheShapes() {
        val (activity, controls) = controls()
        controls.showButtonStyle("jump")
        val card = controls.getChildAt(controls.childCount - 1) as ViewGroup
        val picks = card.all().mapNotNull { it.contentDescription?.toString() }.toSet()
        assertEquals(GameControls.SHAPES.map { activity.getString(it.second) }.toSet(), picks)
        assertEquals(listOf(activity.getString(R.string.controls_shape)), card.all().filterIsInstance<TextView>().map { it.text.toString() }.toList())
        assertTrue("no switches", card.all().none { it is M3Switch })
    }

    private fun controls(): Pair<Activity, GameControls> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = GameControls(activity, null, 1f, sink = FakeSink())
        controls.measure(View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        controls.layout(0, 0, 2400, 1080)
        return activity to controls
    }

    @Test fun everyButtonOffersEachShapeAndKeepsTheOneChosen() {
        val (activity, controls) = controls()
        controls.view.add(ControlButton("bcustom1", listOf(71)))
        for (id in listOf("jump", "bcustom1")) {
            controls.showButtonStyle(id)
            for ((_, name) in GameControls.SHAPES) assertTrue(controls.all().any { it.contentDescription == activity.getString(name) })
            controls.all().first { it.contentDescription == activity.getString(R.string.controls_shape_circle) }.performClick()
            assertEquals(ButtonShape.CIRCLE, controls.view.layout.buttons.first { it.id == id }.shape)
            assertTrue("the card shows the new pick", controls.all().first { it.contentDescription == activity.getString(R.string.controls_shape_circle) }.isSelected)
        }
    }

    @Test fun saveToFileWritesTheEditedLayoutThePickerChose() {
        val (activity, controls) = controls()
        controls.view.replace(controls.view.layout.buttons.first { it.id == "jump" }.copy(shape = ButtonShape.ROUNDED))
        controls.showExport()
        controls.rowOf(activity.getString(R.string.controls_export_save)).performClick()
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(GameControls.REQUEST_EXPORT, started.requestCode)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        assertEquals("Default.crimson-controls.json", started.intent.getStringExtra(Intent.EXTRA_TITLE))

        val file = File.createTempFile("layout", ".json").apply { deleteOnExit() }
        assertTrue(controls.onActivityResult(GameControls.REQUEST_EXPORT, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))))
        val deadline = System.currentTimeMillis() + 5000
        while (file.length() == 0L && System.currentTimeMillis() < deadline) Thread.sleep(20)
        val saved = ControlLayoutStore.decode(file.readText())!!
        assertEquals("Default", saved.name)
        assertEquals(ButtonShape.ROUNDED, saved.buttons.first { it.id == "jump" }.shape)
        file.delete()
    }
}
