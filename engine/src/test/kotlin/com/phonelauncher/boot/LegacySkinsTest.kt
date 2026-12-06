package com.phonelauncher.boot

import com.phonelauncher.core.model.NetworkPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URL
import java.net.URLStreamHandler
import java.util.Base64
import javax.imageio.ImageIO

class LegacySkinsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ask(link: String): Pair<Int, String>? = LegacySkins.request(URL(link))?.let { it[0] as Int to it[1] as String }

    @Test
    fun theOldSkinAndCapeLinksAreRecognized() {
        assertEquals(LegacySkins.SKIN to "Notch", ask("http://skins.minecraft.net/MinecraftSkins/Notch.png"))
        assertEquals(LegacySkins.SKIN to "Notch", ask("http://s3.amazonaws.com/MinecraftSkins/Notch.png"))
        assertEquals(LegacySkins.SKIN to "Notch", ask("http://www.minecraft.net/skin/Notch.png"))
        assertEquals(LegacySkins.CAPE to "Notch", ask("http://skins.minecraft.net/MinecraftCloaks/Notch.png"))
        assertEquals(LegacySkins.CAPE to "Notch", ask("http://www.minecraft.net/cloak/get.jsp?user=Notch"))
        assertEquals(LegacySkins.RESOURCES to "", ask("http://s3.amazonaws.com/MinecraftResources/"))
        assertNull(ask("http://www.minecraft.net/game/joinserver.jsp?user=Notch"))
        assertNull(ask("http://example.com/MinecraftSkins/Notch.png"))
    }

    @Test
    fun everyHostItReachesIsOnTheNetworkGuardsListOrIsMojangsProfileServer() {
        val allowed = NetworkPolicy.ALLOWED
        LegacySkins.HOSTS.forEach { assertTrue("$it is not allowed", it in allowed + NetworkPolicy.PLAYER_PROFILES) }
        assertEquals("the one host added for it", setOf("sessionserver.mojang.com"), NetworkPolicy.PLAYER_PROFILES)
        assertTrue("the launcher's own guard keeps blocking it", NetworkPolicy.PLAYER_PROFILES.none { it in allowed })
    }

    @Test
    fun itsHttpLinksUsePort80() {
        assertEquals(80, URL(null, "http://skins.minecraft.net/MinecraftSkins/Notch.png", offline(null)).defaultPort)
    }

    @Test
    fun onlyANotFoundIsKeptAndAFailedRequestIsAskedAgain() {
        val file = java.io.File(tmp.root, "later.png")
        val skins = offline(file)
        assertNull("the file isn't there yet", skins.answer(LegacySkins.SKIN, "Alex"))
        ImageIO.write(BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB), "png", file)
        assertTrue("asked again after the error", skins.answer(LegacySkins.SKIN, "Alex") != null)

        assertTrue(LegacySkins.isNothing(404))
        assertTrue("an unknown UUID on the profile server", LegacySkins.isNothing(204))
        listOf(429, 500, 503).forEach { assertTrue("$it is a failure, not \"no skin\"", !LegacySkins.isNothing(it)) }
    }

    @Test
    fun textureLinksMustBeOnTexturesMinecraftNetAndGoOverHttps() {
        assertEquals("https://textures.minecraft.net/texture/abc", LegacySkins.textureUrl("http://textures.minecraft.net/texture/abc"))
        assertEquals("https://textures.minecraft.net/texture/abc", LegacySkins.textureUrl("http:\\/\\/textures.minecraft.net\\/texture\\/abc"))
        try {
            LegacySkins.textureUrl("http://evil.example/texture/abc")
            fail("another host was accepted")
        } catch (e: IOException) {
        }
        assertTrue(LegacySkins.isAllowed("sessionserver.mojang.com"))
        assertTrue(!LegacySkins.isAllowed("skins.minecraft.net"))
    }

    @Test
    fun readsTheUuidAndTheSkinSectionFromMojangsReplies() {
        assertEquals("069a79f444e94726a5befca90e38aaf5", LegacySkins.uuidFrom("""{"id" : "069a79f444e94726a5befca90e38aaf5","name" : "Notch"}"""))
        assertNull(LegacySkins.uuidFrom("""{"errorMessage":"not found"}"""))
        val textures = """{"timestamp":1,"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/s","metadata":{"model":"slim"}},"CAPE":{"url":"http://textures.minecraft.net/texture/c"}}}"""
        val profile = """{"id":"x","name":"Alex","properties":[{"name":"textures","value":"${Base64.getEncoder().encodeToString(textures.toByteArray())}"}]}"""
        val decoded = LegacySkins.texturesFrom(profile)!!
        assertEquals(textures, decoded)
        assertEquals("""{"url":"http://textures.minecraft.net/texture/s","metadata":{"model":"slim"}}""", LegacySkins.section(decoded, "SKIN"))
        assertEquals("""{"url":"http://textures.minecraft.net/texture/c"}""", LegacySkins.section(decoded, "CAPE"))
        assertNull(LegacySkins.section("""{"textures":{}}""", "CAPE"))
    }

    @Test
    fun theSecondLayerIsDrawnOverTheFirstSixteenRowsUp() {
        val px = IntArray(64 * 64)
        px[20 * 64 + 20] = 0xff0000ff.toInt()
        px[36 * 64 + 20] = 0xffff0000.toInt()
        px[21 * 64 + 21] = 0xff00ff00.toInt()
        px[37 * 64 + 21] = 0x00ffffff
        val out = LegacySkins.legacyPixels(px, 64, false)
        assertEquals(64 * 32, out.size)
        assertEquals("an opaque overlay pixel wins", 0xffff0000.toInt(), out[20 * 64 + 20])
        assertEquals("a clear overlay pixel leaves the base", 0xff00ff00.toInt(), out[21 * 64 + 21])
    }

    @Test
    fun aSlimArmIsWidenedToFourPixelsByRepeatingItsLastColumn() {
        val px = IntArray(64 * 64)
        for (x in 44..46) px[22 * 64 + x] = 0xff000000.toInt() or x
        for (x in 51..53) px[22 * 64 + x] = 0xff000000.toInt() or x
        for (x in 44..46) px[17 * 64 + x] = 0xff000000.toInt() or x
        val out = LegacySkins.legacyPixels(px, 64, true)
        fun at(x: Int, y: Int) = out[y * 64 + x] and 0xff
        assertEquals(listOf(44, 45, 46, 46), (44..47).map { at(it, 22) })
        assertEquals(listOf(51, 52, 53, 53), (52..55).map { at(it, 22) })
        assertEquals(listOf(44, 45, 46, 46), (44..47).map { at(it, 17) })
    }

    @Test
    fun aModernSkinComesOutAsA64By32Png() {
        val img = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB).apply { setRGB(8, 8, 0xff112233.toInt()) }
        val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        val out = ImageIO.read(ByteArrayInputStream(LegacySkins.legacySkin(png, false)))
        assertEquals(64, out.width)
        assertEquals(32, out.height)
        assertEquals(0xff112233.toInt(), out.getRGB(8, 8))
    }

    private fun offline(file: java.io.File?) =
        LegacySkins(object : URLStreamHandler() { override fun openConnection(u: URL): java.net.URLConnection = throw AssertionError("no network") }, false, "Alex", null, file, false)

    @Test
    fun anOfflinePlayerGetsTheSkinKeptOnThePhoneAndNothingElse() {
        val img = BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB).apply { setRGB(1, 1, 0xff445566.toInt()) }
        val file = tmp.newFile("skin.png").apply { ImageIO.write(img, "png", this) }
        val skins = offline(file)
        val served = skins.answer(LegacySkins.SKIN, "alex")!!
        assertEquals(0xff445566.toInt(), ImageIO.read(ByteArrayInputStream(served)).getRGB(1, 1))
        assertNull("other players stay off the network", skins.answer(LegacySkins.SKIN, "Notch"))
        assertNull(skins.answer(LegacySkins.CAPE, "Alex"))
        assertNull("no skin kept", offline(null).answer(LegacySkins.SKIN, "Alex"))
        assertNull("not a player name", skins.answer(LegacySkins.SKIN, "../Alex"))
    }

    @Test
    fun theDeadSoundListIsAnsweredOnThePhoneSoOldVersionsLoadTheCopiedSounds() {
        val c = URL(null, "http://s3.amazonaws.com/MinecraftResources/", offline(null)).openConnection() as java.net.HttpURLConnection
        assertEquals(404, c.responseCode)
        val skin = URL(null, "http://skins.minecraft.net/MinecraftSkins/Notch.png", offline(null)).openConnection() as java.net.HttpURLConnection
        assertEquals("an offline player's game asks nobody", 404, skin.responseCode)
    }

    @Test
    fun aMissingSkinIsA404ThatOldVersionsReadAsNoSkin() {
        val none = LegacySkins.Answer(URL("http://skins.minecraft.net/MinecraftSkins/x.png"), null)
        assertEquals(404, none.responseCode)
        try {
            none.inputStream
            fail("a 404 has no body")
        } catch (e: FileNotFoundException) {
        }
        val some = LegacySkins.Answer(URL("http://skins.minecraft.net/MinecraftSkins/x.png"), byteArrayOf(1, 2))
        assertEquals(200, some.responseCode)
        assertArrayEquals(byteArrayOf(1, 2), some.inputStream.readBytes())
    }
}
