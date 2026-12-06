package com.phonelauncher.app

import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.fake.FakeEngine
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.LauncherPaths
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class DemoEngineTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Graph {
        fun engine(): Engine
        fun paths(): LauncherPaths
    }

    @Test
    fun theDemoGraphPlaysOnTheFakeEngine() {
        val app = ApplicationProvider.getApplicationContext<HiltTestApplication>()
        DemoMode.marker(app).apply { parentFile?.mkdirs() }.writeText("")
        val graph = EntryPoints.get(app, Graph::class.java)
        assertTrue("engine is ${graph.engine()::class.qualifiedName}", graph.engine() is FakeEngine)
        assertTrue("paths are ${graph.paths()::class.qualifiedName}", graph.paths() is FakeLauncherPaths)
    }
}
