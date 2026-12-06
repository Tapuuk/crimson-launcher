package com.phonelauncher.content.versions

import org.junit.Assert.assertEquals
import org.junit.Test

class MavenMirrorsTest {
    private val central = "https://repo1.maven.org/maven2/"
    private val bmcl = "https://bmclapi2.bangbang93.com/maven/"

    @Test
    fun fabricArtifactsMapToCentralThenBmclapi() {
        assertEquals(
            listOf(central + "net/fabricmc/fabric-loader/0.16.9/fabric-loader-0.16.9.jar", bmcl + "net/fabricmc/fabric-loader/0.16.9/fabric-loader-0.16.9.jar"),
            MavenMirrors.of("https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.16.9/fabric-loader-0.16.9.jar"),
        )
    }

    @Test
    fun quiltAndNeoForgeDropTheirRepositoryFolder() {
        assertEquals(central + "org/quiltmc/quilt-loader/0.26.0/quilt-loader-0.26.0.jar", MavenMirrors.of("https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-loader/0.26.0/quilt-loader-0.26.0.jar").first())
        assertEquals(bmcl + "net/neoforged/neoforge/21.1.77/neoforge-21.1.77-installer.jar", MavenMirrors.of("https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.77/neoforge-21.1.77-installer.jar").last())
    }

    @Test
    fun forgeKeepsItsPath() {
        assertEquals(bmcl + "net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-installer.jar", MavenMirrors.of("https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-installer.jar").last())
    }

    @Test
    fun otherHostsHaveNoMirrors() {
        assertEquals(emptyList<String>(), MavenMirrors.of("https://libraries.minecraft.net/com/mojang/a/1/a-1.jar"))
        assertEquals(emptyList<String>(), MavenMirrors.of("https://repo1.maven.org/maven2/a/b/1/b-1.jar"))
        assertEquals(emptyList<String>(), MavenMirrors.of("not a url"))
    }
}
