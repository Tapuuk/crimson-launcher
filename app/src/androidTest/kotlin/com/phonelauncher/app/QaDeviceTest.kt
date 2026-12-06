package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.app.work.InstanceInstallWorker
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class QaDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private var instanceId: String? = null

    @After fun cleanUp() {
        runBlocking { instanceId?.let { graph.instances().delete(it) } }
    }

    @Test fun withoutAnAccountNoInstallStartsEvenFromADirectWorkRequest() = runBlocking {
        graph.startup().awaitMaintenance()
        assumeTrue("an account is signed in", graph.accounts().accounts.first().isEmpty())
        assertFalse(graph.downloadGate().check())
        val instance = graph.instances().create("Gate test", "1.21.1", Loader.VANILLA, null)
        instanceId = instance.id

        val refused = runCatching { graph.installWork().installInstance(instance.id, deleteOnFailure = false) }.exceptionOrNull()
        assertTrue("$refused", refused is SignInNeededException)

        val wm = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<InstanceInstallWorker>()
            .setInputData(workDataOf("instanceId" to instance.id, "deleteOnFailure" to false))
            .build()
        wm.enqueue(request).await()
        val info = withTimeout(60_000) { wm.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true } }!!
        assertEquals(WorkInfo.State.FAILED, info.state)
        assertEquals(context.getString(R.string.install_failed_signin), info.outputData.getString("error"))
        assertFalse(graph.instances().get(instance.id)!!.installed)
        assertFalse(graph.paths().versionsDir.resolve("1.21.1").resolve("1.21.1.jar").exists())
    }

    @Test fun anOpenedMrpackGoesToModpackImport() = runBlocking {
        graph.startup().awaitMaintenance()
        val shareDir = graph.paths().cacheDir.resolve("share").apply { mkdirs() }
        val name = "Device test pack ${System.nanoTime()}.mrpack"
        val pack = File(shareDir, name)
        ZipOutputStream(pack.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("modrinth.index.json"))
            z.write(
                """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Device test pack","files":[],
                "dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}""".toByteArray(),
            )
            z.closeEntry()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", pack)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/x-modrinth-modpack+zip")
                .setPackage(context.packageName)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val importRoot = graph.paths().cacheDir.resolve("import").resolve("modpack")
        fun imported() = importRoot.listFiles().orEmpty().any { File(it, name).isFile }
        withTimeout(30_000) { while (!imported()) delay(100) }
        val incoming = graph.paths().cacheDir.resolve("incoming").listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }
        assertTrue("left in incoming: $incoming", incoming.none { it.name == name })
        pack.delete()
        Unit
    }
}
