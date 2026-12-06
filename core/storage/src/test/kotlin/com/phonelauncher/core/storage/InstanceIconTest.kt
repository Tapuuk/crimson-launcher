package com.phonelauncher.core.storage

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import com.phonelauncher.core.model.InstanceIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.io.ByteArrayOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InstanceIconTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun panoramaIsSampledByItsLongSide() {
        val sample = InstanceIconStoreImpl.sampleSize(40_000, 300)
        assertTrue(40_000 / sample <= 4096)
        assertEquals(1, InstanceIconStoreImpl.sampleSize(300, 300))
        assertEquals(8, InstanceIconStoreImpl.sampleSize(4000, 3000))
    }

    @Test
    fun portraitPhotoTaggedRotate90ComesOutUpright() {
        val photo = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (x in 0 until 400) for (y in 0 until 200) photo.setPixel(x, y, if (x < 200) Color.RED else Color.BLUE)
        val file = tmp.newFile("photo.jpg")
        file.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val icon = InstanceIconStoreImpl.squareIcon(file.readBytes())!!

        val top = icon.getPixel(icon.width / 2, icon.height / 8)
        val bottom = icon.getPixel(icon.width / 2, icon.height * 7 / 8)
        assertTrue("top is red", Color.red(top) > 200 && Color.blue(top) < 60)
        assertTrue("bottom is blue", Color.blue(bottom) > 200 && Color.red(bottom) < 60)
    }

    @Test
    fun smallNonSquareImageDoesNotRecycleReturnedBitmap() = runBlocking {
        val photo = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val bytes = ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        val icon = InstanceIconStoreImpl.squareIcon(bytes)!!

        assertFalse(icon.isRecycled)
        assertEquals(100, icon.width)
        assertEquals(100, icon.height)
        assertEquals(Color.CYAN, icon.getPixel(50, 50))

        val paths = LauncherPathsImpl({ tmp.root }, Dispatchers.IO)
        val store = InstanceIconStoreImpl(paths, Dispatchers.IO)
        val key = store.save("small-rect", bytes.inputStream())
        assertNotNull(key)
        assertTrue(store.file("small-rect", key!!).isFile)
    }

    @Test
    fun saveWritesToSharedLibraryAndDeduplicatesIdenticalImages() = runBlocking {
        val paths = LauncherPathsImpl({ tmp.root }, Dispatchers.IO)
        val store = InstanceIconStoreImpl(paths, Dispatchers.IO)
        val png = ByteArrayOutputStream().also {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()

        val firstKey = store.save("inst-1", png.inputStream())
        val secondKey = store.save("inst-2", png.inputStream())

        assertNotNull(firstKey)
        assertEquals(firstKey, secondKey)
        assertNotNull(InstanceIcon.savedId(firstKey!!))
        assertTrue(store.file("inst-1", firstKey).isFile)
        assertFalse(store.file("inst-1").exists())
        val saved = store.savedIcons().first()
        assertEquals(listOf(firstKey), saved.map { it.key })
    }

    @Test
    fun legacyPerInstanceIconsImportIntoLibraryAndDeleteCleansBoth() = runBlocking {
        val paths = LauncherPathsImpl({ tmp.root }, Dispatchers.IO)
        val store = InstanceIconStoreImpl(paths, Dispatchers.IO)
        val png = ByteArrayOutputStream().also {
            val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.GREEN)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val legacy = store.file("legacy-pack").apply {
            parentFile?.mkdirs()
            writeBytes(png)
        }

        store.refreshSaved()
        val migratedKey = store.savedKeyForLegacy("legacy-pack")
        assertNotNull(migratedKey)
        assertEquals(listOf(migratedKey), store.savedIcons().first().map { it.key })
        assertTrue(store.file("legacy-pack", migratedKey!!).isFile)

        val result = store.deleteSaved(migratedKey)
        assertTrue(result.deleted)
        assertEquals(setOf("legacy-pack"), result.affectedInstanceIds)
        assertTrue(store.savedIcons().first().isEmpty())
        assertFalse(store.file("legacy-pack", migratedKey).exists())
        assertFalse(legacy.exists())
    }

    @Test
    fun deleteSavedReportsMatchingLegacyInstanceAddedAfterInitialScan() = runBlocking {
        val paths = LauncherPathsImpl({ tmp.root }, Dispatchers.IO)
        val store = InstanceIconStoreImpl(paths, Dispatchers.IO)
        val png = ByteArrayOutputStream().also {
            val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.MAGENTA)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val origLegacy = store.file("orig").apply { parentFile?.mkdirs(); writeBytes(png) }

        store.refreshSaved()
        val key = store.savedKeyForLegacy("orig")!!

        val copiedLegacy = store.file("copy").apply { parentFile?.mkdirs(); writeBytes(png) }
        val result = store.deleteSaved(key)

        assertTrue(result.deleted)
        assertEquals(setOf("orig", "copy"), result.affectedInstanceIds)
        assertFalse(origLegacy.exists())
        assertFalse(copiedLegacy.exists())
    }
}
