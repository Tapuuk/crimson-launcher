package com.phonelauncher.app.ui.icons

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.instance.CopyParts
import com.phonelauncher.core.model.InstanceIcon
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CopyDeleteIconTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    @Test
    fun deletingLibraryIconAfterCopyResetsCopiedLegacyInstanceAndEvictsCache() = runTest(dispatcher) {
        val w = world()
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val icons = InstanceIconChanger(w.instances, w.iconStore, dispatcher) { null }

        w.iconStore.file(FakeData.FORGE_OLD_ID).apply { parentFile?.mkdirs(); writeBytes(png) }
        w.instances.edit(FakeData.FORGE_OLD_ID) { it.copy(icon = InstanceIcon.FILE_PREFIX + "999") }

        icons.refreshSaved()
        val libraryKey = icons.savedKeyForLegacy(FakeData.FORGE_OLD_ID)
        assertNotNull(libraryKey)

        val copied = w.ops.copy(FakeData.FORGE_OLD_ID, "Copied", CopyParts())!!
        assertEquals(InstanceIcon.FILE_PREFIX + "999", copied.icon)
        assertTrue(w.iconStore.file(copied.id).isFile)
        assertNull(icons.savedKeyForLegacy(copied.id))

        val image = bmp.asImageBitmap()
        val origCacheKey = "${FakeData.FORGE_OLD_ID}:${InstanceIcon.FILE_PREFIX}999"
        val copyCacheKey = "${copied.id}:${copied.icon}"
        putCachedIconForTest(libraryKey!!, image)
        putCachedIconForTest(origCacheKey, image)
        putCachedIconForTest(copyCacheKey, image)

        assertTrue(icons.deleteSaved(libraryKey))

        assertTrue(w.iconStore.savedIcons().first().isEmpty())
        assertFalse(w.iconStore.file(FakeData.FORGE_OLD_ID).exists())
        assertFalse(w.iconStore.file(copied.id).exists())
        assertEquals(InstanceIcon.DEFAULT, w.instances.get(FakeData.FORGE_OLD_ID)?.icon)
        assertEquals(InstanceIcon.DEFAULT, w.instances.get(copied.id)?.icon)
        assertFalse(isIconCachedForTest(libraryKey))
        assertFalse(isIconCachedForTest(origCacheKey))
        assertFalse(isIconCachedForTest(copyCacheKey))
    }
}
