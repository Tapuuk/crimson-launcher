package com.phonelauncher.engine

import com.phonelauncher.engine.exit.SessionScrubber
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionScrubberTest {
    @get:Rule val tmp = TemporaryFolder()

    private val token = "eyJraWQiOiJhYmMifQ.payload-part_42.sig"
    private val argv = listOf(
        "java", "-Xmx2G", "com.phonelauncher.boot.Boot", "net.minecraft.client.main.Main",
        "--username", "Steve_99", "--uuid", "069a79f444e94726a5befca90e38aaf5", "--xuid", "2535412345678901",
        "--accessToken", "\${pl_access_token}",
    )
    private val scrubber = SessionScrubber.forLaunch(argv, token)

    @Test fun removesEveryAccountValue() {
        val text = """
            [main/INFO]: Setting user: Steve_99
            uuid 069a79f4-44e9-4726-a5be-fca90e38aaf5 and 069a79f444e94726a5befca90e38aaf5
            xuid=2535412345678901
            Authorization: Bearer $token
            java_command: Main --accessToken someOtherToken123 --version 1.21
        """.trimIndent()
        val out = scrubber.scrub(text)
        for (secret in listOf(token, "Steve_99", "069a79f4", "2535412345678901", "someOtherToken123")) {
            assertFalse("$secret in $out", out.contains(secret))
        }
        assertTrue(out, out.contains("Setting user: <player>"))
        assertTrue(out, out.contains("--accessToken <access token> --version 1.21"))
    }

    @Test fun learnsTheUuidAndNameFromTheOldVersionSkinFix() {
        val uuid = "069a79f444e94726a5befca90e38aaf5"
        val argv164 = listOf(
            "java", "-Xmx2G", "-Dpl.legacySkins=online", "-Dpl.legacySkins.player=Steve_99", "-Dpl.legacySkins.uuid=$uuid",
            "com.phonelauncher.boot.Boot", "net.minecraft.client.main.Main", "--username", "Steve_99", "--session", "\${pl_access_token}",
            "--version", "1.6.4",
        )
        val hsErr = """
            jvm_args: -Xmx2G -Dpl.legacySkins=online -Dpl.legacySkins.player=Steve_99 -Dpl.legacySkins.uuid=$uuid -XX:ErrorFile=/s/hs_err_pid%p.log
            java_command: com.phonelauncher.boot.Boot net.minecraft.client.main.Main --username Steve_99 --session <hidden> --version 1.6.4
            profile 069a79f4-44e9-4726-a5be-fca90e38aaf5
        """.trimIndent()
        val out = SessionScrubber.forLaunch(argv164, token).scrub(hsErr)
        for (secret in listOf(uuid, "069a79f4-44e9", "Steve_99")) assertFalse("$secret in $out", out.contains(secret))
        assertTrue(out, out.contains("-Dpl.legacySkins.player=<player> -Dpl.legacySkins.uuid=<uuid>"))
        assertTrue(out, out.contains("profile <uuid>"))
        assertEquals("only the skin fix names the player", "<player> joined", SessionScrubber.forLaunch(listOf("-Dpl.legacySkins.player=Alex_2"), null).scrub("Alex_2 joined"))
    }

    @Test fun removesTheTokenOldVersionsLogEvenWhenItIsNotKnown() {
        val out = SessionScrubber(emptyMap()).scrub("[Client thread/INFO]: Session ID is token:someOpaqueToken123:069a79f444e94726a5befca90e38aaf5")
        assertFalse(out, out.contains("someOpaqueToken123"))
        assertTrue(out, out.contains("Session ID is token:<access token>:"))
    }

    @Test fun removesAnyJwtEvenWhenItIsNotKnown() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJ4dWlkIjoiMjUzNSJ9.c2lnbmF0dXJlLXBhcnQ"
        val out = SessionScrubber(emptyMap()).scrub("cut line tail $jwt) and more")
        assertFalse(out, out.contains(jwt.substringAfter('.')))
        assertEquals("cut line tail <access token>) and more", out)
        assertEquals("eyJ short.a.b", SessionScrubber(emptyMap()).scrub("eyJ short.a.b"))
    }

    @Test fun leavesWordsThatOnlyContainTheName() {
        assertEquals("Steve_990 <player>", scrubber.scrub("Steve_990 Steve_99"))
        assertEquals("--accessToken \${pl_access_token}", scrubber.scrub("--accessToken \${pl_access_token}"))
        assertEquals("--accessToken 0", SessionScrubber.forLaunch(emptyList(), "0").scrub("--accessToken 0"))
    }

    @Test fun rewritesTextFilesAndDeletesBinariesThatHoldSecrets() {
        val dir = tmp.newFolder("session")
        File(dir, "latest.log").writeText("token $token\n")
        File(dir, "crash-reports").mkdirs()
        File(dir, "crash-reports/crash.txt").writeText("Steve_99 crashed")
        File(dir, "dump.bin").writeBytes(byteArrayOf(0, 1, 2) + token.toByteArray())
        File(dir, "heap.hprof").writeBytes(byteArrayOf(0, 1) + "069a79f444e94726a5befca90e38aaf5".toByteArray(Charsets.UTF_16BE))
        val clean = byteArrayOf(0, 1, 2, 3)
        File(dir, "frames.ring").writeBytes(clean)
        val ownFrames = byteArrayOf(0, 1) + token.toByteArray()
        File(dir, "frames.bin").writeBytes(ownFrames)
        val nameInBinary = byteArrayOf(0, 9) + "Steve_99".toByteArray()
        File(dir, "random.dat").writeBytes(nameInBinary)
        assertEquals(4, scrubber.scrubDir(dir))
        assertEquals("token <access token>\n", File(dir, "latest.log").readText())
        assertEquals("<player> crashed", File(dir, "crash-reports/crash.txt").readText())
        assertFalse(File(dir, "dump.bin").exists())
        assertFalse(File(dir, "heap.hprof").exists())
        assertArrayEquals(clean, File(dir, "frames.ring").readBytes())
        assertArrayEquals(ownFrames, File(dir, "frames.bin").readBytes())
        assertArrayEquals(nameInBinary, File(dir, "random.dat").readBytes())
        assertTrue(dir.walkTopDown().none { it.name.endsWith(".scrub") })
    }

    @Test fun removesATokenTailLeftByASplitRead() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9." + "a".repeat(10) + "Qm9keVBhcnRPZlRoZVRva2Vu_xyz-123." + "c2lnbmF0dXJlLXBhcnQ"
        val s = SessionScrubber.forLaunch(argv, jwt)
        val tail = jwt.substring(jwt.length - 40)
        val head = jwt.substring(0, 30)
        val out = s.scrub("[17:01:02] [Client thread/INFO]: x\n$tail:069a79f444e94726a5befca90e38aaf5)\nnext line $head")
        assertFalse(out, out.contains(tail.substring(tail.length - 12)))
        assertFalse(out, out.contains(head.substring(0, 12)))
        assertTrue(out, out.contains("<access token>:<uuid>)"))
        assertTrue(out, out.startsWith("[17:01:02] [Client thread/INFO]: x\n"))
        assertEquals("plain words stay", s.scrub("plain words stay"))
    }

    @Test fun deletesCompressedAndOversizedFilesThatHoldSecrets() {
        val dir = tmp.newFolder("s2")
        java.util.zip.GZIPOutputStream(File(dir, "old.log.gz").outputStream()).use { it.write("Setting user: Steve_99".toByteArray()) }
        java.util.zip.GZIPOutputStream(File(dir, "clean.log.gz").outputStream()).use { it.write("nothing here".toByteArray()) }
        val big = File(dir, "huge.log")
        big.outputStream().use { out ->
            val line = ByteArray(1 shl 20) { 'x'.code.toByte() }
            repeat(65) { out.write(line) }
            out.write(token.toByteArray())
        }
        assertEquals(2, scrubber.scrubDir(dir))
        assertFalse(File(dir, "old.log.gz").exists())
        assertFalse(big.exists())
        assertTrue(File(dir, "clean.log.gz").exists())
    }

    @Test fun findsTokenPiecesInBinaryAndCompressedFiles() {
        val piece = token.substring(9, 9 + 12)
        val dir = tmp.newFolder("s3")
        File(dir, "be.bin").writeBytes(byteArrayOf(0, 3) + "xx$piece".toByteArray(Charsets.UTF_16BE))
        File(dir, "le.bin").writeBytes(byteArrayOf(0, 3) + piece.toByteArray(Charsets.UTF_16LE) + byteArrayOf(5))
        File(dir, "utf8.bin").writeBytes(byteArrayOf(0) + piece.toByteArray() + byteArrayOf(0))
        File(dir, "short.bin").writeBytes(byteArrayOf(0) + piece.substring(1).toByteArray())
        java.util.zip.GZIPOutputStream(File(dir, "tail.log.gz").outputStream()).use { it.write("lost head $piece)".toByteArray()) }
        assertEquals(4, scrubber.scrubDir(dir))
        assertEquals(listOf("short.bin"), dir.list()!!.toList())
    }

    @Test fun copiesBinariesOnlyWithoutSecrets() {
        val src = tmp.newFile("a.bin").apply { writeBytes(byteArrayOf(0) + token.toByteArray()) }
        val dst = File(tmp.root, "out/a.bin")
        scrubber.copy(src, dst)
        assertFalse(dst.exists())
        src.writeBytes(byteArrayOf(0, 7))
        scrubber.copy(src, dst)
        assertArrayEquals(byteArrayOf(0, 7), dst.readBytes())
    }
}
