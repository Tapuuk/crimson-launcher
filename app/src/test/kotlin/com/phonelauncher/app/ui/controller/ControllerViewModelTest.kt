package com.phonelauncher.app.ui.controller

import android.content.Context
import android.content.ContextWrapper
import com.phonelauncher.core.model.LauncherPaths
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ControllerViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun buildingTheViewModelTouchesNoFolders() {
        var filesDirCalls = 0
        var gameDirCalls = 0
        val files = tmp.newFolder("files")
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File {
                filesDirCalls++
                return files
            }
        }
        val paths = object : LauncherPaths by FakePaths(tmp.root) {
            override fun gameDir(instanceId: String): File {
                gameDirCalls++
                return File(tmp.root, instanceId)
            }
        }
        val vm = ControllerViewModel("inst", paths, context as Context)
        assertEquals(0, filesDirCalls)
        assertEquals(0, gameDirCalls)

        vm.store.effective()
        assertEquals(1, filesDirCalls)
        assertEquals(1, gameDirCalls)
    }

    private class FakePaths(root: File) : LauncherPaths {
        override val root = root
        override val instancesDir = File(root, "instances")
        override val sessionsDir = File(root, "sessions")
        override val runtimesDir = File(root, "runtimes")
        override val librariesDir = File(root, "libraries")
        override val assetsDir = File(root, "assets")
        override val versionsDir = File(root, "versions")
        override val cacheDir = File(root, "cache")
        override fun gameDir(instanceId: String) = File(instancesDir, instanceId)
        override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
        override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
        override suspend fun ensureCreated() = Unit
    }
}
