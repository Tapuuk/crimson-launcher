package com.phonelauncher.content.worlds

import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

class ServersDatTest {
    @get:Rule val tmp = TemporaryFolder()

    /** servers.dat as the game writes it: uncompressed, root compound "" with a list of compounds. */
    private fun vanillaBytes(): ByteArray = ByteArrayOutputStream().also { b ->
        DataOutputStream(b).apply {
            writeByte(10); writeUTF("")
            writeByte(9); writeUTF("servers"); writeByte(10); writeInt(3)
            writeByte(8); writeUTF("ip"); writeUTF("mc.example.net")
            writeByte(8); writeUTF("name"); writeUTF("Example ☃")
            writeByte(8); writeUTF("icon"); writeUTF("iVBORw0KGgo=")
            writeByte(1); writeUTF("acceptTextures"); writeByte(1)
            writeByte(0)
            writeByte(8); writeUTF("ip"); writeUTF("localhost:25599")
            writeByte(8); writeUTF("name"); writeUTF("Local")
            writeByte(0)
            writeByte(1); writeUTF("hidden"); writeByte(1)
            writeByte(8); writeUTF("ip"); writeUTF("direct.example")
            writeByte(8); writeUTF("name"); writeUTF("Direct")
            writeByte(0)
            writeByte(0)
        }
    }.toByteArray()

    @Test
    fun readsTheGamesServerList() {
        val dat = ServersDat(tmp.root)
        dat.file.writeBytes(vanillaBytes())
        val list = dat.read()
        assertEquals(listOf("Example ☃", "Local", "Direct"), list.map { it.name })
        assertEquals("mc.example.net", list[0].address)
        assertEquals("iVBORw0KGgo=", list[0].iconBase64)
        assertEquals(true, list[0].acceptTextures)
        assertNull(list[1].acceptTextures)
        assertEquals(true, list[2].hidden)
    }

    @Test
    fun rewritingKeepsEveryEntryIncludingHidden() {
        val dat = ServersDat(tmp.root)
        dat.file.writeBytes(vanillaBytes())
        val list = dat.read()
        dat.write(list.filterNot { it.hidden })
        assertEquals(list, ServersDat(tmp.root).read())
        val root = Nbt.readFile(dat.file)
        assertEquals(3, root.tag.list("servers")!!.items.size)
    }

    @Test
    fun addReorderRemoveAndReopenMatches() {
        val dat = ServersDat(tmp.root)
        dat.file.writeBytes(vanillaBytes())
        val visible = dat.read().filterNot { it.hidden }.toMutableList()
        visible += ServerEntry("New one", "10.0.2.2:25599")
        visible.add(0, visible.removeAt(2))
        visible.removeAt(2)
        visible[1] = visible[1].copy(name = "Example renamed", acceptTextures = false)
        dat.write(visible)

        val reopened = ServersDat(tmp.root).read()
        assertEquals(listOf("New one", "Example renamed", "Direct"), reopened.map { it.name })
        assertEquals(false, reopened[1].acceptTextures)
        assertEquals("iVBORw0KGgo=", reopened[1].iconBase64)
        assertEquals(listOf(false, false, true), reopened.map { it.hidden })
    }

    @Test
    fun keepsTagsItDoesNotKnow() {
        val dat = ServersDat(tmp.root)
        dat.write(listOf(ServerEntry("A", "a.example", extra = mapOf("preventsChatReports" to Tag.Byte(1)))))
        val again = ServersDat(tmp.root).read().single()
        assertEquals(Tag.Byte(1), again.extra["preventsChatReports"])
    }

    @Test
    fun missingFileIsAnEmptyList() {
        assertEquals(emptyList<ServerEntry>(), ServersDat(File(tmp.root, "nope")).read())
    }

    @Test
    fun writesUncompressedLikeTheGame() {
        val dat = ServersDat(tmp.root)
        dat.write(listOf(ServerEntry("A", "a.example")))
        assertArrayEquals(byteArrayOf(10, 0, 0, 9), dat.file.readBytes().copyOf(4))
    }

    @Test
    fun editsApplyToTheFileAsItIsNowSoTheGamesChangesSurvive() {
        val dat = ServersDat(tmp.root)
        val a = ServerEntry("A", "a.example.org")
        val b = ServerEntry("B", "b.example.org")
        dat.write(listOf(a, b))
        val onScreen = dat.read()
        val c = ServerEntry("C", "c.example.org", iconBase64 = "game-icon")
        dat.write(listOf(c, b, a))

        dat.update(ServerEdits.remove(listOf(ServerEdits.ref(onScreen, 0))))
        assertEquals(listOf("C", "B"), dat.read().map { it.name })
        dat.update(ServerEdits.restore(listOf(0 to onScreen[0])))
        assertEquals(listOf("A", "C", "B"), dat.read().map { it.name })
        dat.update(ServerEdits.move(ServerEdits.ref(onScreen, 1), 0))
        assertEquals(listOf("B", "A", "C"), dat.read().map { it.name })
        dat.update(ServerEdits.replace(ServerEdits.ref(onScreen, 0), a.copy(name = "A2")))
        dat.update(ServerEdits.icons(mapOf("b.example.org" to "fresh")))
        assertEquals(listOf("B", "A2", "C"), dat.read().map { it.name })
        assertEquals(listOf("fresh", null, "game-icon"), dat.read().map { it.iconBase64 })
    }

    @Test
    fun identicalDuplicatesAreEditedOneAtATime() {
        val dat = ServersDat(tmp.root)
        val a = ServerEntry("A", "a.example.org")
        dat.write(listOf(a, a, ServerEntry("B", "b.example.org"), a))
        val list = dat.read()
        dat.update(ServerEdits.remove(listOf(ServerEdits.ref(list, 1))))
        assertEquals(listOf("A", "B", "A"), dat.read().map { it.name })
        dat.update(ServerEdits.restore(listOf(1 to list[1])))
        assertEquals(listOf("A", "A", "B", "A"), dat.read().map { it.name })
        dat.update(ServerEdits.replace(ServerEdits.ref(list, 3), a.copy(name = "Last")))
        assertEquals(listOf("A", "A", "B", "Last"), dat.read().map { it.name })
    }

    @Test
    fun anUnreadableFileIsKeptAsideAndTheEditStillLands() {
        val dat = ServersDat(tmp.root)
        dat.file.writeBytes(byteArrayOf(10, 0, 0, 9, 0, 7))
        dat.update(ServerEdits.add(ServerEntry("A", "a.example.org")))
        assertEquals(listOf("A"), dat.read().map { it.name })
        assertTrue(File(tmp.root, "servers.dat.unreadable").isFile)
    }

    @Test
    fun iconBoundsComeFromThePngHeader() {
        fun png(w: Int, h: Int) = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82) +
            java.nio.ByteBuffer.allocate(8).putInt(w).putInt(h).array()
        assertEquals(64 to 64, ServerIcon.size(png(64, 64)))
        assertTrue(ServerIcon.fits(png(16, 32)))
        assertFalse(ServerIcon.fits(png(65, 64)))
        assertFalse(ServerIcon.fits(png(64, 30_000)))
        assertFalse(ServerIcon.fits(png(0, 64)))
        assertFalse(ServerIcon.fits(png(-1, 64)))
        assertFalse(ServerIcon.fits(byteArrayOf(1, 2, 3)))
        assertFalse(ServerIcon.fits(ByteArray(24)))
    }
}
