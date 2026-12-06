package com.phonelauncher.content.files

import com.phonelauncher.content.install.UnsafePathException
import com.phonelauncher.content.minecraft.Artifact
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.Library
import com.phonelauncher.content.minecraft.LibraryDownloads
import com.phonelauncher.content.minecraft.MavenCoordinate
import com.phonelauncher.content.versions.ForgeArtifacts
import com.phonelauncher.core.model.Loader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SafeFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rejects(what: String, block: () -> Unit) {
        try {
            block()
            fail(what)
        } catch (_: UnsafePathException) {
        }
    }

    @Test
    fun idsAllowOnlyPlainNames() {
        listOf("1.21.1", "fabric-loader-0.20.1-1.21.1", "0.16.3+mixin.0.8.7", "b1.7.3", "neoforge-21.1.267").forEach {
            assertEquals(it, SafePaths.id(it, "id"))
        }
        listOf("..", ".", "", "a/b", "a\\b", "/abs", "a\u0000b", "a b", "..%2f").forEach { rejects(it) { SafePaths.id(it, "id") } }
    }

    @Test
    fun sha1MustBeFortyLowercaseHex() {
        assertEquals("a".repeat(40), SafePaths.sha1("a".repeat(40), "hash"))
        listOf("A".repeat(40), "a".repeat(39), "../" + "a".repeat(37), "").forEach { rejects(it) { SafePaths.sha1(it, "hash") } }
    }

    @Test
    fun relativePathsStayUnderTheBase() {
        val base = tmp.newFolder("libraries")
        assertEquals(File(base, "org/ow2/asm/asm.jar"), SafePaths.resolve(base, "org/ow2/asm/asm.jar", "path"))
        listOf("../x.jar", "a/../../x.jar", "/etc/passwd", "a\\..\\x", "a//b", "./a", "a/\u0000", "", "a/..").forEach {
            rejects(it) { SafePaths.resolve(base, it, "path") }
        }
    }

    @Test
    fun symlinkOutOfTheBaseIsRejected() {
        val base = tmp.newFolder("base")
        val outside = tmp.newFolder("outside")
        java.nio.file.Files.createSymbolicLink(File(base, "link").toPath(), outside.toPath())
        rejects("link") { SafePaths.resolve(base, "link/x.jar", "path") }
    }

    @Test
    fun mavenCoordinatesAndArtifactPathsAreChecked() {
        assertEquals("net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar", MavenCoordinate.parse("net.fabricmc:intermediary:1.21.1").path)
        listOf("a:..:1", "a:b:../../x", "a/b:c:1", "a:b:1:../x", "a:b:1@../x", "..:b:1").forEach {
            rejects(it) { MavenCoordinate.parse(it) }
        }
        val lib = Library(name = "a:b:1", downloads = LibraryDownloads(artifact = Artifact(path = "../../evil.jar", url = "https://x/a.jar", sha1 = "a".repeat(40))))
        rejects("artifact.path") { Libraries.resolve(lib) }
    }

    @Test
    fun installerUrlRejectsUnsafeVersions() {
        rejects("loader") { ForgeArtifacts.installerUrl(Loader.NEOFORGE, "1.21.1", "21.1.1/../../x") }
        rejects("mc") { ForgeArtifacts.installerUrl(Loader.FORGE, "1.21.1/..", "52.1.2") }
    }

    @Test
    fun atomicWriteCopyAndMoveReplaceWithoutLeftovers() {
        val dir = tmp.newFolder("d")
        val target = File(dir, "a.json")
        AtomicFiles.write(target, "one")
        AtomicFiles.write(target, "two")
        assertEquals("two", target.readText())

        val source = File(tmp.root, "src.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        AtomicFiles.copy(source, File(dir, "copy.bin"))
        assertArrayEquals(byteArrayOf(1, 2, 3), File(dir, "copy.bin").readBytes())

        AtomicFiles.move(source, target)
        assertFalse(source.exists())
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        assertEquals(setOf("a.json", "copy.bin"), dir.list()!!.toSet())
    }
}
