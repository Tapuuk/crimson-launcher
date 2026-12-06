package com.phonelauncher.app.debug

import android.content.Context
import android.os.StrictMode
import com.phonelauncher.app.di.DemoFakes
import com.phonelauncher.app.fake.FakeAccountManager
import com.phonelauncher.app.fake.FakeAutoSetup
import com.phonelauncher.app.fake.FakeCompatChecker
import com.phonelauncher.app.fake.FakeCompatHistory
import com.phonelauncher.app.fake.FakeCrashDoctor
import com.phonelauncher.app.fake.FakeDeviceProfiler
import com.phonelauncher.app.fake.FakeDiagnosticsRecorder
import com.phonelauncher.app.fake.FakeEngine
import com.phonelauncher.app.fake.FakeFixApplier
import com.phonelauncher.app.fake.FakeFixHistory
import com.phonelauncher.app.fake.FakeHeapPolicy
import com.phonelauncher.app.fake.FakeInstanceInstaller
import com.phonelauncher.app.fake.FakeInstanceRepository
import com.phonelauncher.app.fake.FakeLaunchHistory
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.fake.FakeModInstaller
import com.phonelauncher.app.fake.FakeModRepository
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.app.fake.FakeSessionStore
import com.phonelauncher.app.fake.FakeSettingsRepository
import com.phonelauncher.app.fake.FakeVersionRepository
import com.phonelauncher.core.model.LauncherPaths
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** The demo runs on fakes while files/demo-mode exists; [DemoStart] creates and removes it. */
object DemoMode {
    fun marker(context: Context) = File(context.filesDir, "demo-mode")
}

@Singleton
class DemoFakesImpl @Inject constructor(
    @ApplicationContext context: Context,
    private val profiler: Provider<FakeDeviceProfiler>,
    private val setup: Provider<FakeAutoSetup>,
    private val heap: Provider<FakeHeapPolicy>,
    private val accounts: Provider<FakeAccountManager>,
    private val versions: Provider<FakeVersionRepository>,
    private val installer: Provider<FakeInstanceInstaller>,
    private val modRepo: Provider<FakeModRepository>,
    private val mods: Provider<FakeModInstaller>,
    private val importer: Provider<FakeModpackImporter>,
    private val compat: Provider<FakeCompatChecker>,
    private val compatHist: Provider<FakeCompatHistory>,
    private val doctor: Provider<FakeCrashDoctor>,
    private val sessions: Provider<FakeSessionStore>,
    private val recorder: Provider<FakeDiagnosticsRecorder>,
    private val applier: Provider<FakeFixApplier>,
    private val fixHist: Provider<FakeFixHistory>,
    private val instances: Provider<FakeInstanceRepository>,
    private val settings: Provider<FakeSettingsRepository>,
    private val launches: Provider<FakeLaunchHistory>,
    private val fakeEngine: Provider<FakeEngine>,
) : DemoFakes {
    override val active: Boolean = startupDiskAccess { DemoMode.marker(context).exists() }
    override val launcherPaths: LauncherPaths by lazy { startupDiskAccess { FakeLauncherPaths(context.filesDir.resolve("launcher")) } }
    override val engine get() = fakeEngine.get()
    override val deviceProfiler get() = profiler.get()
    override val autoSetup get() = setup.get()
    override val heapPolicy get() = heap.get()
    override val accountManager get() = accounts.get()
    override val versionRepository get() = versions.get()
    override val instanceInstaller get() = installer.get()
    override val modRepository get() = modRepo.get()
    override val modInstaller get() = mods.get()
    override val modpackImporter get() = importer.get()
    override val compatChecker get() = compat.get()
    override val compatHistory get() = compatHist.get()
    override val crashDoctor get() = doctor.get()
    override val sessionStore get() = sessions.get()
    override val diagnosticsRecorder get() = recorder.get()
    override val fixApplier get() = applier.get()
    override val fixHistory get() = fixHist.get()
    override val instanceRepository get() = instances.get()
    override val settingsRepository get() = settings.get()
    override val launchHistory get() = launches.get()
}

@Module
@InstallIn(SingletonComponent::class)
interface DemoFakesBinding {
    @Binds
    fun demoFakes(impl: DemoFakesImpl): DemoFakes
}

/**
 * Hilt builds these while injecting the Application on the main thread, and which modules to bind
 * can't wait for a background read. It is a debug-only check of one small file, so StrictMode is told to allow it.
 */
private inline fun <T> startupDiskAccess(block: () -> T): T {
    val policy = StrictMode.allowThreadDiskWrites()
    try {
        return block()
    } finally {
        StrictMode.setThreadPolicy(policy)
    }
}
