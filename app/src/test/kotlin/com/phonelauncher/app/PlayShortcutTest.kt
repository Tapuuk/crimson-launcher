package com.phonelauncher.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.instance.InstanceShortcuts
import com.phonelauncher.app.instance.PlayShortcutActivity
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.Loader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayShortcutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val noIcons = object : InstanceIconStore {
        override fun file(instanceId: String): File = File(context.cacheDir, "missing.png")
        override suspend fun save(instanceId: String, input: java.io.InputStream): String? = null
        override suspend fun deleteSaved(key: String) = com.phonelauncher.core.model.DeletedIcon(deleted = false)
    }

    private fun instance(loader: Loader, icon: String = InstanceIcon.DEFAULT, frame: IconFrame? = null) = Instance(
        id = "inst-${loader.name}",
        name = loader.name,
        minecraftVersion = "1.21.4",
        loader = loader,
        createdAtEpochMs = 1L,
        icon = icon,
        iconFrame = frame,
    )

    private fun pixels(bitmap: Bitmap): List<Int> {
        val out = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(out, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return out.toList()
    }

    @Test
    fun onlyOurOwnShortcutsCanStartAGame() {
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(ComponentName(context, PlayShortcutActivity::class.java), 0).exported)
        assertTrue(pm.queryIntentActivities(Intent(InstanceShortcuts.ACTION_PLAY), 0).isEmpty())
        assertEquals(PlayShortcutActivity::class.java.name, InstanceShortcuts.intent(context, "any").component?.className)
    }

    @Test
    fun defaultLoaderIconsRenderDistinctFramedBitmaps() {
        val grass = pixels(InstanceShortcuts.iconBitmap(context, instance(Loader.VANILLA, icon = "grass"), noIcons))
        val byLoader = Loader.entries.associateWith { loader ->
            pixels(InstanceShortcuts.iconBitmap(context, instance(loader), noIcons))
        }
        Loader.entries.forEach { loader ->
            assertNotEquals("$loader must not fall back to grass", grass, byLoader.getValue(loader))
        }
        assertEquals(Loader.entries.size, byLoader.values.toSet().size)
    }

    @Test
    fun iconFrameShapesAreAppliedToShortcutBitmaps() {
        val circle = InstanceShortcuts.iconBitmap(context, instance(Loader.FABRIC, frame = IconFrame.CIRCLE), noIcons)
        val square = InstanceShortcuts.iconBitmap(context, instance(Loader.FABRIC, frame = IconFrame.ROUNDED_SQUARE), noIcons)
        assertEquals(0, Color.alpha(circle.getPixel(0, 0)))
        assertTrue(Color.alpha(circle.getPixel(circle.width / 2, circle.height / 2)) > 0)
        assertNotEquals(pixels(circle), pixels(square))
    }
}
