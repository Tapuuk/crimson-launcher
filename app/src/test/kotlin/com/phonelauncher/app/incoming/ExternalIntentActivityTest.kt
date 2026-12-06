package com.phonelauncher.app.incoming

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.R
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ExternalIntentActivityTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    class PackProvider : ContentProvider() {
        companion object {
            var reportedSize: Long = 16L
            var displayName: String = "pack.mrpack"
            var blockOpen: CountDownLatch? = null
            var bytes: ByteArray = byteArrayOf(1, 2, 3, 4)
        }

        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/x-modrinth-modpack+zip"
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val values = Array<Any?>(cols.size) { i ->
                when (cols[i]) {
                    OpenableColumns.DISPLAY_NAME -> displayName
                    OpenableColumns.SIZE -> reportedSize
                    else -> null
                }
            }
            return MatrixCursor(cols).apply { addRow(values) }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            blockOpen?.await(5, TimeUnit.SECONDS)
            val pipe = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(bytes) }
            return pipe[0]
        }
    }

    @Before
    fun setUp() {
        hilt.inject()
        PackProvider.displayName = "pack.mrpack"
        PackProvider.reportedSize = 16L
        PackProvider.blockOpen = null
        PackProvider.bytes = byteArrayOf(1, 2, 3, 4)
        Robolectric.buildContentProvider(PackProvider::class.java)
            .create(ProviderInfo().apply { authority = AUTHORITY; exported = true })
    }

    @Test
    fun tooLargeIncomingShowsExplicitTooLargeToast() {
        PackProvider.reportedSize = ExternalIntentActivity.MODPACK_LIMIT + 1L
        val app = ApplicationProvider.getApplicationContext<HiltTestApplication>()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("content://$AUTHORITY/pack.mrpack"))
            .setClass(app, ExternalIntentActivity::class.java)

        val controller = Robolectric.buildActivity(ExternalIntentActivity::class.java, intent).setup()
        val activity = controller.get()
        val deadline = System.currentTimeMillis() + 5_000L
        while (!activity.isFinishing && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(activity.isFinishing)
        assertEquals(app.getString(R.string.import_link_too_large), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun incomingCopyShowsComposeContentInsteadOfEmptyWindow() {
        val gate = CountDownLatch(1)
        PackProvider.blockOpen = gate
        val app = ApplicationProvider.getApplicationContext<HiltTestApplication>()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("content://$AUTHORITY/pack.mrpack"))
            .setClass(app, ExternalIntentActivity::class.java)

        val controller = Robolectric.buildActivity(ExternalIntentActivity::class.java, intent).setup()
        val activity = controller.get()
        try {
            val deadline = System.currentTimeMillis() + 5_000L
            while (activity.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content).childCount == 0 &&
                System.currentTimeMillis() < deadline
            ) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            val content = activity.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
            assertTrue("Expected Compose content view while copying", content.childCount > 0)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun copyEndingInBackgroundHandsOffWhenUserReturns() {
        PackProvider.bytes = mrpack()
        PackProvider.reportedSize = PackProvider.bytes.size.toLong()
        val app = ApplicationProvider.getApplicationContext<HiltTestApplication>()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("content://$AUTHORITY/pack.mrpack"))
            .setClass(app, ExternalIntentActivity::class.java)

        val controller = Robolectric.buildActivity(ExternalIntentActivity::class.java, intent).create()
        val activity = controller.get()
        val until = System.currentTimeMillis() + 1_000L
        while (System.currentTimeMillis() < until) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(!activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)

        controller.start()
        val deadline = System.currentTimeMillis() + 5_000L
        while (!activity.isFinishing && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(ExternalIntentActivity.ACTION_INCOMING_MODPACK, started?.action)
        assertTrue(java.io.File(started!!.getStringExtra(ExternalIntentActivity.EXTRA_FILE)!!).exists())
    }

    private fun mrpack(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("modrinth.index.json"))
            zip.write("""{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Pack","files":[],"dependencies":{"minecraft":"1.20.1"}}""".toByteArray())
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private companion object {
        const val AUTHORITY = "com.phonelauncher.test.incoming"
    }
}
