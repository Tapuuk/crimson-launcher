package com.phonelauncher.app

import com.phonelauncher.app.ui.create.CreateUiState
import com.phonelauncher.app.ui.instance.version.VersionUiState
import com.phonelauncher.core.model.Loader
import org.junit.Assert.assertEquals
import org.junit.Test

/** Auto picks the loader version the installer would pick on its own: the newest stable one. */
class LoaderAutoVersionTest {
    private val list = listOf("0.27.0-beta.1", "0.26.4", "0.26.3")

    @Test
    fun createAutoSkipsAPreRelease() {
        assertEquals("0.26.4", CreateUiState(loader = Loader.QUILT, loaderVersions = list).autoLoaderVersion)
    }

    @Test
    fun versionChangeAutoSkipsAPreRelease() {
        val state = VersionUiState(minecraftVersion = "1.21.1", loader = Loader.QUILT, loaderVersions = list)
        assertEquals("0.26.4", state.target?.loaderVersion)
    }

    @Test
    fun onlyPreReleasesStillGiveOne() {
        assertEquals("0.27.0-beta.1", CreateUiState(loaderVersions = listOf("0.27.0-beta.1")).autoLoaderVersion)
    }
}
