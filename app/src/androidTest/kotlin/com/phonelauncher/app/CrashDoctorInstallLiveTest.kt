package com.phonelauncher.app

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Live: a Fabric missing-dependency crash goes through the app's real graph. The crash doctor offers InstallMod,
 * the fix looks the mod up on Modrinth, downloads it and installs it into the instance. Needs network.
 */
@RunWith(AndroidJUnit4::class)
class CrashDoctorInstallLiveTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test fun missingFabricApiIsInstalledFromModrinth() = runBlocking {
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val instances = graph.instances()
        val paths = graph.paths()
        val inst = instances.create("H2 live missing dependency", "1.20.1", Loader.FABRIC, "0.16.10")
        try {
            val modsDir = paths.modsDir(inst.id)
            writeModJar(File(modsDir, "ad_astra-fabric-1.20.1-1.15.19.jar"), "ad_astra")
            val session = recordCrash(inst)

            val diagnosis = graph.doctor().analyze(session)
            Log.i(TAG, "diagnosis=${diagnosis.signatureId} fixes=${diagnosis.fixes}")
            assertEquals("missing_dependency_fabric", diagnosis.signatureId)
            val fix = diagnosis.fixes.filterIsInstance<Fix.InstallMod>().first()
            assertEquals("fabric-api", fix.name)

            val t0 = System.nanoTime()
            val record = graph.fixApplier().apply(inst, fix, "crash_doctor:${diagnosis.signatureId}")
            Log.i(TAG, "installed in ${(System.nanoTime() - t0) / 1_000_000} ms: ${record.undoData}")
            val jar = File(modsDir, record.undoData.getValue("installed"))
            assertTrue(jar.name, jar.isFile && jar.name.startsWith("fabric-api-") && jar.name.contains("1.20.1"))
            assertEquals("fabric-api", fabricModId(jar))
            assertTrue(graph.modInstaller().installed(inst).any { it.fileName == jar.name && it.enabled })
            assertTrue(File(paths.cacheDir, "scan").walk().none { it.name.startsWith("fabric-api-") })

            val undo = graph.fixApplier().undo(graph.fixHistory().forInstance(inst.id).single { it.id == record.id })
            assertTrue(undo.skipped.isEmpty())
            assertFalse(jar.exists())
            assertTrue(File(modsDir, "ad_astra-fabric-1.20.1-1.15.19.jar").isFile)
        } finally {
            val backups = File(paths.root, "fix-backups/${inst.id}").apply { mkdirs() }
            File(backups, "planted").writeText("x")
            instances.delete(inst.id)
            assertFalse("fix backups outlived the instance", backups.exists())
        }
    }

    private suspend fun recordCrash(inst: Instance): File {
        val gameDir = graph.paths().gameDir(inst.id)
        val device = graph.profiler().profile()
        val config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList())
        val session = graph.recorder().start(SessionStart(inst, device, config, graph.modInstaller().installed(inst), "test"))
        File(gameDir, "logs").mkdirs()
        File(gameDir, "logs/latest.log").writeText(FABRIC_MISSING_DEPENDENCY_LOG)
        session.attach(Handle(gameDir))
        session.close(ExitInfo(1, null, ExitReason.JAVA_CRASH, System.currentTimeMillis()))
        withTimeout(30_000) { session.awaitClosed() }
        return session.dir
    }

    private fun writeModJar(file: File, id: String) {
        file.parentFile!!.mkdirs()
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("fabric.mod.json"))
            z.write("""{"schemaVersion":1,"id":"$id","version":"1.15.19","depends":{"fabric-api":"*"}}""".toByteArray())
            z.closeEntry()
        }
    }

    private fun fabricModId(jar: File): String = ZipFile(jar).use { z ->
        JSONObject(z.getInputStream(z.getEntry("fabric.mod.json")).bufferedReader().readText()).getString("id")
    }

    private class Handle(override val gameDir: File) : GameHandle {
        override val frames = object : FrameTimeSource {
            override val capacity = FrameTimeSource.RING_CAPACITY
            override fun drain(out: LongArray) = 0
            override fun droppedCount() = 0L
        }
        override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
        override suspend fun awaitExit() = ExitInfo(1, null, ExitReason.JAVA_CRASH, 0)
        override fun stop() = Unit
    }

    private companion object {
        const val TAG = "CrashDoctorLive"

        /** The head of https://github.com/FabricMC/fabric-api/issues/4306, as in the crash doctor's missing_dependency_fabric fixture. */
        val FABRIC_MISSING_DEPENDENCY_LOG = """
            Incompatible mods found!
            net.fabricmc.loader.impl.FormattedException: Some of your mods are incompatible with the game or each other!
            A potential solution has been determined, this may resolve your problem:
            	 - Install fabric-api, version 0.92.2+1.20.1 or later.
            More details:
            	 - Mod 'Ad Astra' (ad_astra) 1.15.19 requires any version of fabric-api, which is missing!
        """.trimIndent() + "\n"
    }
}
