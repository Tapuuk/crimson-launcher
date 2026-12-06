package com.phonelauncher.engine.gameoptions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayerDefaultsSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun appliesGlobalFovToUntouchedInstanceAndFollowsUpdates() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val options = File(gameDir, "options.txt")
        options.writeText("version:3955\nfov:0.0\nrenderDistance:8\n")

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 95))
        assertEquals(95, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
        assertTrue("fov:0.625" in options.readLines())

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 105))
        assertEquals(105, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
        assertTrue("fov:0.875" in options.readLines())
    }

    @Test
    fun leavesInGameEditAloneAndStopsUpdatingFromGlobalDefaults() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val options = File(gameDir, "options.txt")
        options.writeText("fov:0.0\n")

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 95))
        assertEquals(95, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)

        // Player opens in-game Video Settings and moves FOV to 82 degrees.
        options.writeText("fov:0.3\n")
        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 110))
        assertEquals(82, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
        assertEquals(listOf("fov:0.3"), options.readLines())
    }

    @Test
    fun leavesPreExistingCustomFovUntouchedWhenGlobalDefaultIsSet() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val options = File(gameDir, "options.txt")
        options.writeText("fov:0.75\n")

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 90))
        assertEquals(100, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
        assertFalse(File(instanceDir, PlayerDefaultsSync.MARKER_FILE).exists())
    }

    @Test
    fun explicitInstanceOverrideEvenAt70StaysProtectedFromGlobalDefaults() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        GameOptionsFile(gameDir).setFov(70)
        PlayerDefaultsSync.markOverridden(instanceDir, PlayerOption.FOV, "1.21.10")

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 100))
        assertEquals(70, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
    }

    @Test
    fun clearingGlobalDefaultRestoresPriorValueOrRemovesAddedLine() {
        val instWithLine = tmp.newFolder("inst1")
        val gameWithLine = tmp.newFolder("game1")
        File(gameWithLine, "options.txt").writeText("fov:0.0\n")
        PlayerDefaultsSync.apply(instWithLine, gameWithLine, "1.21.10", PlayerDefaults(fovDegrees = 95))
        PlayerDefaultsSync.apply(instWithLine, gameWithLine, "1.21.10", PlayerDefaults())
        assertEquals(listOf("fov:0.0"), File(gameWithLine, "options.txt").readLines())
        assertFalse(File(instWithLine, PlayerDefaultsSync.MARKER_FILE).exists())

        val instNoLine = tmp.newFolder("inst2")
        val gameNoLine = tmp.newFolder("game2")
        File(gameNoLine, "options.txt").writeText("renderDistance:8\n")
        PlayerDefaultsSync.apply(instNoLine, gameNoLine, "1.21.10", PlayerDefaults(fovDegrees = 95))
        assertEquals(listOf("renderDistance:8", "fov:0.625"), File(gameNoLine, "options.txt").readLines())
        PlayerDefaultsSync.apply(instNoLine, gameNoLine, "1.21.10", PlayerDefaults())
        assertEquals(listOf("renderDistance:8"), File(gameNoLine, "options.txt").readLines())
        assertFalse(File(instNoLine, PlayerDefaultsSync.MARKER_FILE).exists())
    }

    @Test
    fun noDefaultsAndNoMarkerIsACompleteNoOp() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val options = File(gameDir, "options.txt")

        PlayerDefaultsSync.apply(instanceDir, gameDir, "26.3", PlayerDefaults())
        assertFalse(options.exists())
        assertFalse(File(instanceDir, PlayerDefaultsSync.MARKER_FILE).exists())
    }

    @Test
    fun autoJumpRespectsVersionVanillaDefaultAcross1194Boundary() {
        val instOld = tmp.newFolder("instOld")
        val gameOld = tmp.newFolder("gameOld")
        File(gameOld, "options.txt").writeText("autoJump:true\n")
        PlayerDefaultsSync.apply(instOld, gameOld, "1.18.2", PlayerDefaults(autoJump = false))
        assertEquals(false, GameOptionsFile(gameOld).player("1.18.2").autoJump)

        val instOldCustom = tmp.newFolder("instOldCustom")
        val gameOldCustom = tmp.newFolder("gameOldCustom")
        File(gameOldCustom, "options.txt").writeText("autoJump:false\n")
        PlayerDefaultsSync.apply(instOldCustom, gameOldCustom, "1.18.2", PlayerDefaults(autoJump = true))
        assertEquals(false, GameOptionsFile(gameOldCustom).player("1.18.2").autoJump)

        val instNew = tmp.newFolder("instNew")
        val gameNew = tmp.newFolder("gameNew")
        File(gameNew, "options.txt").writeText("autoJump:false\n")
        PlayerDefaultsSync.apply(instNew, gameNew, "1.21.10", PlayerDefaults(autoJump = true))
        assertEquals(true, GameOptionsFile(gameNew).player("1.21.10").autoJump)
    }

    @Test
    fun preservesModpackDefaultsAndPreviewReadsInheritedFovWithoutDiskWrite() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val packOptions = File(gameDir, "config/modpack_defaults/options.txt").apply { parentFile.mkdirs() }
        packOptions.writeText("guiScale:3\nrenderDistance:8\n")

        val preview = PlayerDefaultsSync.preview(
            packOptions.readText(),
            instanceDir,
            "26.3",
            PlayerDefaults(fovDegrees = 95, guiScale = 1),
        )
        assertEquals(95, GameOptionsFile.player(preview, "26.3").fovDegrees)
        assertEquals(3, GameOptionsFile.player(preview, "26.3").guiScale)
        assertFalse(File(gameDir, "options.txt").exists())

        PlayerDefaultsSync.apply(instanceDir, gameDir, "26.3", PlayerDefaults(fovDegrees = 95, guiScale = 1))
        val applied = GameOptionsFile(gameDir).player("26.3")
        assertEquals(95, applied.fovDegrees)
        assertEquals(3, applied.guiScale)
    }

    @Test
    fun applyNewInstanceSetsAllChosenDefaultsOverModpackAndRestoresPackValueIfCleared() {
        val instanceDir = tmp.newFolder("inst")
        val gameDir = tmp.newFolder("game")
        val packOptions = File(gameDir, "config/modpack_defaults/options.txt").apply { parentFile.mkdirs() }
        packOptions.writeText("guiScale:3\nfov:0.0\n")

        PlayerDefaultsSync.applyNewInstance(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 95, guiScale = 1))
        val first = GameOptionsFile(gameDir).player("1.21.10")
        assertEquals(95, first.fovDegrees)
        assertEquals(1, first.guiScale)

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults(fovDegrees = 105, guiScale = 2))
        val updated = GameOptionsFile(gameDir).player("1.21.10")
        assertEquals(105, updated.fovDegrees)
        assertEquals(2, updated.guiScale)

        PlayerDefaultsSync.apply(instanceDir, gameDir, "1.21.10", PlayerDefaults())
        val restored = GameOptionsFile(gameDir).player("1.21.10")
        assertEquals(70, restored.fovDegrees)
        assertEquals(3, restored.guiScale)
    }
}
