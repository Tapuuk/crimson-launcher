package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchGuardsTest {
    private val profile = LaunchProfile(
        id = "1.21.1-fabric", minecraftVersion = "1.21.1", loader = Loader.FABRIC, mainClass = "m", javaMajorVersion = 21,
        classpath = emptyList(), clientJar = "c", libraryDirectory = "l", assetsRoot = "a", assetIndex = "17", gameAssets = "g",
        versionType = "release", jvmArgs = emptyList(), gameArgs = emptyList(),
    )
    private val instance = Instance(id = "i", name = "I", minecraftVersion = "1.21.1", loader = Loader.FABRIC, createdAtEpochMs = 0)

    @Test fun aProfileMatchesOnlyItsOwnVersionAndLoader() {
        assertTrue(profile.matches(instance))
        assertTrue(profile.matches(instance.copy(loaderVersion = "0.16.0")))
        assertFalse(profile.matches(instance.copy(minecraftVersion = "1.21.4")))
        assertFalse(profile.matches(instance.copy(loader = Loader.VANILLA)))
    }

    @Test fun theEnginesVariablesAreReserved() {
        for (name in listOf("JAVA_HOME", "PATH", "HOME", "TMPDIR", "LD_LIBRARY_PATH", "LD_PRELOAD", "AMETHYST_RENDERER", "POJAVEXEC_EGL", "POJAV_NATIVEDIR", "MESA_GL_VERSION_OVERRIDE", "MESA_GLSL_VERSION_OVERRIDE", "MESA_GLSL_CACHE_DIR", "MG_DIR_PATH", "GALLIUM_DRIVER", "MESA_LOADER_DRIVER_OVERRIDE", "MESA_ANDROID_NO_KMS_SWRAST")) {
            assertTrue(name, ReservedEnv.contains(name))
        }
        for (name in listOf("FOO", "JAVA_TOOL_OPTIONS", "LIBGL_ES", "_JAVA_OPTIONS", "MESA_VK_WSI_PRESENT_MODE", "MESA_NO_ERROR", "ZINK_DESCRIPTORS")) assertFalse(name, ReservedEnv.contains(name))
    }

    @Test fun anInstancePlaysAsItsOwnAccountWhileItIsSignedIn() {
        fun account(id: String) = Account(id, id, id, null, ownsGame = true, accessTokenExpiresAtEpochMs = 0)
        val steve = account("steve")
        val alex = account("alex")
        assertEquals(alex, InstanceSettings().playAs(listOf(steve, alex), alex))
        assertEquals(steve, InstanceSettings(accountId = "steve").playAs(listOf(steve, alex), alex))
        assertEquals("signed out since", alex, InstanceSettings(accountId = "gone").playAs(listOf(steve, alex), alex))
        assertEquals(null, InstanceSettings(accountId = "gone").playAs(emptyList(), null))
    }
}
