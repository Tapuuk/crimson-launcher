package com.phonelauncher.app

import com.phonelauncher.app.domain.raisedFor
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.index.ModJava
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ModJavaLaunchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world(java: Int?, runtimeOverride: Int? = null) = FakeWorld(tmp.root, backgroundScope, dispatcher).apply {
        val instance = instance()
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
        instances.update(instance.copy(
            minecraftVersion = "1.16.5", javaMajorVersion = java,
            settings = instance.settings.copy(runtimeOverride = runtimeOverride),
        ))
    }

    private suspend fun FakeWorld.instance(): Instance = instances.get(FakeData.FABRIC_ID)!!

    private suspend fun FakeWorld.add(fileName: String, java: String?) {
        val jar = File(paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }, fileName)
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            val depends = java?.let { ""","depends":{"java":"$it"}""" }.orEmpty()
            zip.write("""{"schemaVersion":1,"id":"${fileName.removeSuffix(".jar")}","version":"1.0","name":"x"$depends}""".toByteArray())
            zip.closeEntry()
        }
        val cached = File(tmp.newFolder(), fileName).apply { writeText("x") }
        mods.install(cached, ModMetadata(ModSource.LOCAL, modId = fileName, name = fileName, version = "1.0", sha1 = fileName), instance())
    }

    private fun FakeWorld.modJava() = ModJava(JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), io), paths)

    @Test
    fun aModThatNeedsJava16RaisesAJava8GameToTheLowestRuntimeThatMeetsIt() = runTest(dispatcher) {
        val w = world(java = 8)
        w.add("caffeine.jar", ">=16")
        assertEquals(17, w.modJava().raisedFor(w.engine, w.instance(), w.mods.installed(w.instance()))?.major)
    }

    @Test
    fun modsThatAskForNothingLeaveTheGamesOwnRuntime() = runTest(dispatcher) {
        val w = world(java = 8)
        w.add("plain.jar", null)
        w.add("old.jar", ">=8")
        assertNull(w.modJava().raisedFor(w.engine, w.instance(), w.mods.installed(w.instance())))
    }

    @Test
    fun aRuntimeThePlayerPickedIsNeverRaised() = runTest(dispatcher) {
        val w = world(java = 8, runtimeOverride = 8)
        w.add("caffeine.jar", ">=16")
        assertNull(w.modJava().raisedFor(w.engine, w.instance(), w.mods.installed(w.instance())))
    }

    @Test
    fun theLaunchStartsTheGameOnTheRaisedJava() = runTest(dispatcher) {
        val w = world(java = 8)
        w.add("caffeine.jar", ">=16")
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val seen = mutableListOf<Int?>()
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
                seen += instance.javaMajorVersion
                return w.engine.launch(instance, config, account, session)
            }
        }
        val launcher = LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor,
            { w.phoneSafe }, backgroundScope, dispatcher, null, w.modJava(),
        )
        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)
        assertEquals(listOf<Int?>(17), seen)
        assertEquals(8, w.instance().javaMajorVersion)
    }
}
