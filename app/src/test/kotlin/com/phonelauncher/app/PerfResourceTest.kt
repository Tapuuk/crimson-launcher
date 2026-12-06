package com.phonelauncher.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.phonelauncher.app.domain.ProgressThrottle
import com.phonelauncher.app.launch.ForgeLoadingError
import com.phonelauncher.app.ui.icons.Downsample
import com.phonelauncher.app.ui.icons.ImageMemory
import com.phonelauncher.app.ui.icons.isIconCachedForTest
import com.phonelauncher.app.ui.icons.putCachedIconForTest
import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.app.ui.instance.packs.PackIcons
import com.phonelauncher.app.ui.logs.LogBuffer
import com.phonelauncher.app.ui.logs.LogSearch
import com.phonelauncher.app.ui.logs.LogTail
import com.phonelauncher.app.ui.logs.linesDroppedSince
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PerfResourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }
            .compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Test
    fun aScreenshotThumbnailDecodesAtCellSize() {
        val shot = tmp.newFile("shot.png").apply { writeBytes(png(3200, 1440)) }
        // A 1440 px wide phone with three columns has 480 px cells; halving alone stopped at 720.
        val image = Downsample.file(shot, 480)!!
        assertEquals(480, minOf(image.width, image.height))
        assertEquals(1067, image.width, 1)
        assertTrue(image.byteCount < 2_100_000)
    }

    @Test
    fun anImageSmallerThanTheTargetIsNotBlownUp() {
        val small = Downsample.bytes(png(64, 64), 256)!!
        assertEquals(64, small.width)
        assertEquals(1, Downsample.options(64, 64, 256).inSampleSize)
        assertFalse(Downsample.options(64, 64, 256).inScaled && Downsample.options(64, 64, 256).inDensity != 0)
    }

    @Test
    fun packIconsDecodeSmallAndOnlyOnce() {
        val zip = tmp.newFile("Pack.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("pack.mcmeta")); out.write("""{"pack":{"description":"x"}}""".toByteArray()); out.closeEntry()
            out.putNextEntry(ZipEntry("pack.png")); out.write(png(512, 512)); out.closeEntry()
        }
        assertNull(PackFiles.list(zip.parentFile!!, icons = false).single().icon)
        val first = PackIcons.of(zip)!!
        assertEquals(PackIcons.ICON_PX, first.width)
        assertSame(first, PackIcons.of(zip))
        zip.setLastModified(zip.lastModified() + 5_000)
        assertTrue(PackIcons.of(zip) !== first)
    }

    @Test
    fun aTrimDropsCachedIcons() {
        putCachedIconForTest("trim:key", Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap())
        assertTrue(isIconCachedForTest("trim:key"))
        ImageMemory.clear()
        assertFalse(isIconCachedForTest("trim:key"))
    }

    @Test
    fun theLogTailIsReadOncePerChangeForBothChecks() {
        val log = tmp.newFile("latest.log").apply { writeText("[main/INFO]: loading\n") }
        val watch = ForgeLoadingError.TailWatch(log, 0)
        assertEquals(ForgeLoadingError.Verdict(), watch.read())
        watch.read()
        assertEquals(1, watch.reads)
        log.appendText("Exception in thread \"Worker\" java.lang.OutOfMemoryError: Java heap space\n")
        assertEquals(ForgeLoadingError.Verdict(forgeError = false, heapExhausted = true), watch.read())
        assertEquals(2, watch.reads)
    }

    @Test
    fun aLogSnapshotIsAViewThatNeverChanges() {
        val buffer = LogBuffer(maxLines = 3000)
        buffer.add((1..2000).map { "line $it" })
        val before = buffer.snapshot()
        buffer.add((2001..3500).map { "line $it" })
        val after = buffer.snapshot()
        assertEquals(2000, before.size)
        assertEquals("line 2000", before.last().text)
        assertEquals(3000, after.size)
        assertEquals("line 501", after.first().text)
    }

    @Test
    fun aGrowingLogIsSearchedOnlyWhereItGrew() {
        val buffer = LogBuffer(maxLines = 500)
        buffer.add((1..300).map { if (it % 7 == 0) "needle $it" else "hay $it" })
        val old = buffer.snapshot()
        val oldMatches = LogSearch.find(old, "needle")
        buffer.add((301..450).map { if (it % 7 == 0) "needle $it" else "hay $it" })
        val grown = buffer.snapshot()
        assertEquals(0, linesDroppedSince(old, grown))
        assertEquals(LogSearch.find(grown, "needle"), LogSearch.find(grown, "needle", LogSearch.Previous(old, oldMatches)))
        buffer.add((451..700).map { if (it % 7 == 0) "needle $it" else "hay $it" })
        val slid = buffer.snapshot()
        val dropped = linesDroppedSince(grown, slid)
        if (dropped != null) assertEquals(200, dropped)
        assertEquals(LogSearch.find(slid, "needle"), LogSearch.find(slid, "needle", LogSearch.Previous(grown, LogSearch.find(grown, "needle"))))
    }

    @Test
    fun aCutOffReadSaysThereIsMore() {
        val f = tmp.newFile("game.txt")
        f.writeText(("x".repeat(99) + "\n").repeat(50_000))
        val tail = LogTail(f)
        assertTrue(tail.read().more)
        assertFalse(tail.read().more)
    }

    @Test
    fun progressGoesThroughAtMostOncePerInterval() {
        var now = 0L
        val throttle = ProgressThrottle(200) { now }
        val passed = (0 until 100).count { now += 10; throttle.pass() }
        assertEquals(5, passed)
        now += 1
        assertTrue(throttle.pass(last = true))
    }

    private fun assertEquals(expected: Int, actual: Int, slack: Int) =
        assertTrue("expected $expected ± $slack, got $actual", kotlin.math.abs(expected - actual) <= slack)
}
