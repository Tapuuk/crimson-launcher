package com.phonelauncher.app.ui.settings.skins

import androidx.compose.ui.graphics.asAndroidBitmap
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.ui.components.LookupsLimited
import com.phonelauncher.app.ui.components.NoPlayerSkin
import com.phonelauncher.app.ui.components.NoSuchPlayer
import com.phonelauncher.app.ui.components.NotATexture
import com.phonelauncher.app.ui.settings.skins.FakeTextureHost.Companion.reply
import com.phonelauncher.core.model.MAX_SKIN_BYTES
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinTexturesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val host = FakeTextureHost()
    private val textures by lazy { host.textures(FakeLauncherPaths(tmp.root)) }

    @Test
    fun aTextureIsFetchedOverHttpsOnceAndThenReadFromDisk() = runBlocking {
        val png = skinPng()
        host.answer = { reply(it, 200, png) }
        assertArrayEquals(png, textures.bytes(TEXTURE + HASH))
        assertArrayEquals(png, textures.bytes(TEXTURE + HASH))
        assertEquals(1, host.requests.size)
        assertEquals("https", host.requests.single().url.scheme)
    }

    @Test
    fun aLoadedHeadIsThereSynchronouslyForTheFirstFrame() = runBlocking {
        val png = skinPng()
        host.answer = { reply(it, 200, png) }
        assertEquals(null, textures.cachedHead(TEXTURE + HASH, null))
        val head = textures.head(TEXTURE + HASH)
        assertTrue(head != null && textures.cachedHead(TEXTURE + HASH, null) === head)
    }

    @Test
    fun aMissingOrOversizedTextureIsNotATextureButAServerErrorIsTheNetwork() = runBlocking {
        fun failure(code: Int, size: Int = 10): IOException? {
            host.answer = { reply(it, code, ByteArray(size)) }
            return runCatching { runBlocking { textures.bytes(TEXTURE + HASH) } }.exceptionOrNull() as IOException?
        }
        assertTrue(failure(404) is NotATexture)
        assertTrue(failure(200, MAX_SKIN_BYTES + 1) is NotATexture)
        val server = failure(503)
        assertTrue(server != null && server !is NotATexture)
        assertTrue(runCatching { textures.bytes("https://example.com/texture/$HASH") }.exceptionOrNull() is NotATexture)
        assertFalse(tmp.root.walk().any { it.name.startsWith("raw-") })
    }

    @Test
    fun aMicrosoftHeadHidesTheSolidHatOfAnOldSkin() = runBlocking {
        val face = 0xFFC08060.toInt()
        val png = skinPng(height = 32) { x, y ->
            when {
                x in 8 until 16 && y in 8 until 16 -> face
                x >= 32 -> 0xFFFF0000.toInt()
                else -> 0
            }
        }
        host.answer = { reply(it, 200, png) }
        val head = textures.head(TEXTURE + HASH)!!.asAndroidBitmap()
        assertEquals(8, head.width)
        assertEquals(0xFFC08060.toInt(), head.getPixel(3, 3))
        assertTrue(tmp.root.walk().any { it.name == "face-$HASH.png" })
    }

    @Test
    fun aPlayersSkinIsFoundByNameWithItsModel() = runBlocking {
        host.answer = { r ->
            when (r.url.host) {
                "api.minecraftservices.com" -> reply(r, 200, """{"id":"$UUID","name":"Notch"}""".toByteArray())
                "sessionserver.mojang.com" -> reply(r, 200, profile("""{"SKIN":{"url":"$TEXTURE$HASH","metadata":{"model":"slim"}}}""").toByteArray())
                else -> reply(r, 404)
            }
        }
        val found = textures.playerSkin(" notch ")
        assertEquals("Notch", found.name)
        assertEquals(TEXTURE + HASH, found.url)
        assertEquals(SkinVariant.SLIM, found.variant)
        assertEquals(listOf("/minecraft/profile/lookup/name/notch", "/session/minecraft/profile/$UUID"), host.requests.map { it.url.encodedPath })
        assertTrue(host.requests.all { it.isHttps })
    }

    @Test
    fun anUnknownNameADefaultSkinAndABadAnswerEachSaySo() = runBlocking {
        fun failure(): IOException? = runCatching { runBlocking { textures.playerSkin("Nobody_Here") } }.exceptionOrNull() as IOException?
        host.answer = { reply(it, 404) }
        assertTrue(failure() is NoSuchPlayer)
        host.answer = { r ->
            if (r.url.host == "api.minecraftservices.com") reply(r, 200, """{"id":"$UUID","name":"Nobody_Here"}""".toByteArray())
            else reply(r, 200, profile("{}").toByteArray())
        }
        assertTrue(failure() is NoPlayerSkin)
        host.answer = { reply(it, 200, "not json".toByteArray()) }
        assertTrue(failure().let { it != null && it !is NoSuchPlayer && it !is NoPlayerSkin })
        host.answer = { reply(it, 503) }
        assertTrue(failure().let { it != null && it !is NoSuchPlayer && it !is LookupsLimited })
        host.answer = { reply(it, 429) }
        assertTrue(failure() is LookupsLimited)

        host.requests.clear()
        assertTrue(runCatching { textures.playerSkin("../../x") }.exceptionOrNull() is NoSuchPlayer)
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun aSkinWithoutModelMetadataIsClassicAndBrokenTexturesAreUnreadable() = runBlocking {
        fun answer(value: String) {
            host.answer = { r ->
                if (r.url.host == "api.minecraftservices.com") reply(r, 200, """{"id":"$UUID","name":"Notch"}""".toByteArray())
                else reply(r, 200, """{"id":"$UUID","properties":[{"name":"textures","value":"$value"}]}""".toByteArray())
            }
        }
        host.answer = { r ->
            if (r.url.host == "api.minecraftservices.com") reply(r, 200, """{"id":"$UUID","name":"Notch"}""".toByteArray())
            else reply(r, 200, profile("""{"SKIN":{"url":"$TEXTURE$HASH"}}""").toByteArray())
        }
        assertEquals(SkinVariant.CLASSIC, textures.playerSkin("Notch").variant)

        for (broken in listOf("not*base64!", Base64.getEncoder().encodeToString("not json".toByteArray()))) {
            answer(broken)
            val e = runCatching { textures.playerSkin("Notch") }.exceptionOrNull()
            assertTrue("$broken gave $e", e is IOException && e !is NoSuchPlayer && e !is NoPlayerSkin)
        }
    }

    @Test
    fun aPreviewWithACapeShowsItOnTheBackAndACapeThatFailsIsLeftOff() = runBlocking {
        val cape = skinPng(height = 32) { _, _ -> 0xFFAA0000.toInt() }
        val skin = skinPng()
        host.answer = { reply(it, 200, cape) }
        val dressed = textures.preview(skin, slim = false, capeUrl = TEXTURE + HASH)!!
        val capeBack = dressed.capeBack!!.asAndroidBitmap()
        val elytraBack = dressed.elytraBack!!.asAndroidBitmap()
        assertTrue((0 until capeBack.width).any { x -> (0 until capeBack.height).any { y -> capeBack.getPixel(x, y) == 0xFFAA0000.toInt() } })
        assertTrue(elytraBack.width > dressed.back.width)

        for (failure in listOf<(okhttp3.Request) -> okhttp3.Response>({ reply(it, 404) }, { throw IOException("offline") }, { reply(it, 200, "not a png".toByteArray()) })) {
            host.answer = failure
            val bare = textures.preview(skin, slim = false, capeUrl = TEXTURE + "abcdef0123456789")!!
            assertEquals(null, bare.capeBack)
            assertEquals(null, bare.elytraBack)
            assertEquals(dressed.back.width, bare.back.width)
        }
    }

    private fun profile(textures: String): String {
        val value = Base64.getEncoder().encodeToString("""{"profileId":"$UUID","textures":$textures}""".toByteArray())
        return """{"id":"$UUID","name":"Notch","properties":[{"name":"textures","value":"$value"}]}"""
    }

    private companion object {
        const val UUID = "069a79f444e94726a5befca90e38aaf5"
    }
}
