package com.phonelauncher.app.files

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.File

@RunWith(RobolectricTestRunner::class)
class GameFilesProviderNotifyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() {
        scope.cancel()
    }

    @Test
    fun writeModeOpenDocumentNotifiesParentChildrenUriOnClose() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val world = FakeWorld(tmp.newFolder("world"), scope, Dispatchers.IO)
        val authority = GameFilesProvider.authority(context)
        val provider = Robolectric.buildContentProvider(GameFilesProvider::class.java)
            .create(
                ProviderInfo().apply {
                    this.authority = authority
                    exported = true
                    grantUriPermissions = true
                    readPermission = Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = Manifest.permission.MANAGE_DOCUMENTS
                },
            )
            .get()
        provider.testDeps = object : GameFilesProvider.Deps {
            override fun paths(): LauncherPaths = world.paths
            override fun instances(): InstanceRepository = world.instances
            override fun edits(): ContentEdits = world.edits
            override fun scope(): CoroutineScope = scope
        }

        val instanceId = "notify-test-instance"
        val modsDir = File(world.paths.instancesDir, "$instanceId/mods").apply { mkdirs() }
        val modFile = File(modsDir, "a.jar").apply { writeText("old") }
        val docId = "$instanceId/mods/a.jar"
        val expectedChildrenUri = DocumentsContract.buildChildDocumentsUri(authority, "$instanceId/mods")
        val resolverShadow = Shadows.shadowOf(context.contentResolver)

        provider.openDocument(docId, "r", null).close()
        Thread.sleep(50)
        assertFalse(resolverShadow.getNotifiedUris().any { it.uri == expectedChildrenUri })

        val pfd = provider.openDocument(docId, "wt", null)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            out.write("new".toByteArray())
            out.flush()
            assertFalse(resolverShadow.getNotifiedUris().any { it.uri == expectedChildrenUri })
        }

        val deadline = System.currentTimeMillis() + 5_000
        while (resolverShadow.getNotifiedUris().none { it.uri == expectedChildrenUri }) {
            if (System.currentTimeMillis() > deadline) fail("parent children URI was not notified after close")
            Thread.sleep(20)
        }
        assertEquals("new", modFile.readText())
    }
}
