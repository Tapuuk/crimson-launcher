package com.phonelauncher.app.security

import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.app.ui.instance.packs.PackFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackFilesBoundsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(f: File, vararg entries: Pair<String, ByteArray>): File {
        ZipOutputStream(f.outputStream()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return f
    }

    /** Rewrites the uncompressed size the central directory gives for [name], as a hostile zip can. */
    private fun lieAboutSize(f: File, name: String, size: Int) {
        val bytes = f.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i <= bytes.size - 46) {
            if (buf.getInt(i) == 0x02014b50) {
                val nameLen = buf.getShort(i + 28).toInt() and 0xffff
                if (String(bytes, i + 46, nameLen) == name) buf.putInt(i + 24, size)
                i += 46 + nameLen
            } else {
                i++
            }
        }
        f.writeBytes(bytes)
    }

    private fun bigMcmeta(): ByteArray =
        ("""{"pack":{"pack_format":34,"description":"Big"},"pad":"""" + " ".repeat(4 * 1024 * 1024) + "\"}").toByteArray()

    @Test
    fun anOversizedPackMcmetaReadsAsUnreadable() {
        val pack = PackFiles.read(zip(File(tmp.root, "big.zip"), "pack.mcmeta" to bigMcmeta()))
        assertNull(pack.description)
        assertNull(pack.formats)
        assertEquals("big.zip", pack.fileName)
    }

    @Test
    fun anOversizedPackMcmetaInAFolderReadsAsUnreadable() {
        val dir = File(tmp.root, "folder").apply { mkdirs() }
        File(dir, "pack.mcmeta").writeBytes(bigMcmeta())
        assertNull(PackFiles.read(dir).description)
    }

    @Test
    fun aPackPngThatLiesAboutItsSizeIsNotLoaded() {
        val f = zip(File(tmp.root, "icon.zip"), "pack.png" to ByteArray(4 * 1024 * 1024))
        lieAboutSize(f, "pack.png", 100)
        assertNull(PackFiles.read(f).icon)
    }

    @Test
    fun anOversizedVersionJsonGivesNoFormat() {
        val text = """{"pack_version":{"resource":34},"pad":"""" + " ".repeat(4 * 1024 * 1024) + "\"}"
        val jar = zip(File(tmp.root, "client.jar"), "version.json" to text.toByteArray())
        assertNull(PackFormat.ofGame(jar, "99.0"))
    }

    @Test
    fun ordinaryPacksStillRead() {
        val mcmeta = """{"pack":{"pack_format":34,"description":"Fine"}}""".toByteArray()
        val pack = PackFiles.read(zip(File(tmp.root, "ok.zip"), "pack.mcmeta" to mcmeta, "pack.png" to ByteArray(10) { 1 }))
        assertEquals("Fine", pack.description)
        assertEquals(10, pack.icon?.size)
        val jar = zip(File(tmp.root, "ok.jar"), "version.json" to """{"pack_version":{"resource":34}}""".toByteArray())
        assertEquals(34, PackFormat.ofGame(jar, "99.0"))
    }
}
