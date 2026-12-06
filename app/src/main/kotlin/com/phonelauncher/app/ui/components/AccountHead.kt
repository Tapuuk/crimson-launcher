package com.phonelauncher.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.MAX_SKIN_BYTES
import com.phonelauncher.core.model.SkinPixels
import com.phonelauncher.core.model.SkinRender
import com.phonelauncher.core.model.SkinVariant
import com.phonelauncher.core.model.SkinView
import com.phonelauncher.core.model.isSkinPng
import kotlinx.coroutines.flow.flowOf
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import java.io.File
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.phonelauncher.core.net.SkinClient
import okhttp3.OkHttpClient
import okhttp3.Request

/** The link answered, but not with a texture that fits a skin. */
class NotATexture(message: String) : IOException(message)

/** No Minecraft player has the name asked for. */
class NoSuchPlayer : IOException("No such player")

/** The player has no skin of their own, so the game gives them a default one. */
class NoPlayerSkin : IOException("The player wears a default skin")

/** Mojang asked the phone to wait before looking up more players. */
class LookupsLimited : IOException("HTTP 429")

/** The skin a player is wearing now: its texture link and model, under the name as Minecraft spells it. */
class PlayerSkinLink(val name: String, val url: String, val variant: SkinVariant)

/** A skin's flat front and back views, and whether its arms look slim; with a cape, the back with it and with elytra. */
class SkinPreview(
    val front: ImageBitmap,
    val back: ImageBitmap,
    val looksSlim: Boolean,
    val capeBack: ImageBitmap? = null,
    val elytraBack: ImageBitmap? = null,
)

/**
 * Skin and cape textures from textures.minecraft.net, cut down to a head or a cape front and cached on disk, and the
 * same for skins in the phone's [library].
 */
@Singleton
class SkinTextures @Inject constructor(
    @param:SkinClient private val http: OkHttpClient,
    paths: LauncherPaths,
    val library: SkinLibrary,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val dir = File(paths.cacheDir, "skins")
    private val memory = LruCache<String, ImageBitmap>(32)

    /** Drawn like [localHead], so an old skin's solid hat stays hidden. */
    suspend fun head(skinUrl: String): ImageBitmap? = cut(skinUrl, "face") { raw -> decode(raw)?.let { SkinRender.head(it).bitmap() } }

    suspend fun capeFront(capeUrl: String): ImageBitmap? = cut(capeUrl, "cape") { raw ->
        BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let { Bitmap.createBitmap(it, 1, 1, 10, 16) }
    }

    /**
     * The texture itself, kept on disk; textures never change under the same id. Throws [NotATexture] when the link
     * has no texture or one too big for a skin, and IOException when the network fails.
     */
    suspend fun bytes(url: String): ByteArray = withContext(io) {
        val https = https(url) ?: throw NotATexture("Not a texture URL")
        val cached = textureId(url)?.let { File(dir, "raw-$it.png") }
        cached?.takeIf { it.isFile }?.let { return@withContext it.readBytes() }
        val raw = http.newCall(Request.Builder().url(https).build()).execute().use { r ->
            if (r.code in 400..499) throw NotATexture("HTTP ${r.code}")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val source = r.body.source()
            if (source.request(MAX_SKIN_BYTES + 1L)) throw NotATexture("Too big for a skin")
            source.readByteArray()
        }
        if (cached != null) {
            dir.mkdirs()
            val tmp = File(dir, "${cached.name}.tmp")
            tmp.writeBytes(raw)
            tmp.renameTo(cached)
        }
        raw
    }

    /**
     * The skin [name] wears now, looked up on Mojang's servers. Throws [NoSuchPlayer], [NoPlayerSkin], [LookupsLimited], and
     * IOException when the network fails.
     */
    suspend fun playerSkin(name: String): PlayerSkinLink = withContext(io) {
        try {
            findPlayerSkin(name.trim())
        } catch (e: IllegalArgumentException) {
            throw IOException("Unreadable profile", e)
        }
    }

    private fun findPlayerSkin(n: String): PlayerSkinLink {
        if (!PLAYER_NAME.matches(n)) throw NoSuchPlayer()
        val found = json(LOOKUP + n) ?: throw NoSuchPlayer()
        val uuid = found["id"]?.jsonPrimitive?.contentOrNull ?: throw NoSuchPlayer()
        val profile = json(SESSION_PROFILE + uuid) ?: throw NoSuchPlayer()
        val encoded = profile["properties"]?.jsonArray
            ?.firstOrNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull == "textures" }
            ?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull ?: throw NoPlayerSkin()
        val textures = Json.parseToJsonElement(String(Base64.getDecoder().decode(encoded))).jsonObject["textures"]?.jsonObject
        val skin = textures?.get("SKIN")?.jsonObject ?: throw NoPlayerSkin()
        val url = skin["url"]?.jsonPrimitive?.contentOrNull?.takeIf { https(it) != null } ?: throw NoPlayerSkin()
        val slim = skin["metadata"]?.jsonObject?.get("model")?.jsonPrimitive?.contentOrNull == "slim"
        return PlayerSkinLink(found["name"]?.jsonPrimitive?.contentOrNull ?: n, url, if (slim) SkinVariant.SLIM else SkinVariant.CLASSIC)
    }

    /** Null for an empty or not-found answer, which is how Mojang says there is no such player. */
    private fun json(url: String): JsonObject? = http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
        if (r.code == 204 || r.code == 400 || r.code == 404) return null
        if (r.code == 429) throw LookupsLimited()
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        val source = r.body.source()
        if (source.request(MAX_PROFILE_BYTES + 1L)) throw IOException("Profile too big")
        val text = source.readUtf8()
        if (text.isBlank()) null else Json.parseToJsonElement(text).jsonObject
    }

    /**
     * Front and back views of [png], or null when it isn't a skin. [slim] null uses what the arms look like. A [capeUrl]
     * that can't be loaded leaves the cape off.
     */
    suspend fun preview(png: ByteArray, slim: Boolean? = null, capeUrl: String? = null): SkinPreview? = withContext(io) {
        val pixels = decode(png) ?: return@withContext null
        val looksSlim = SkinRender.looksSlim(pixels)
        val s = slim ?: looksSlim
        val back = SkinRender.back(pixels, s)
        val cape = capeUrl?.let { url ->
            try {
                decode(bytes(url))
            } catch (e: IOException) {
                null
            }
        }
        SkinPreview(
            SkinRender.front(pixels, s).image(), back.image(), looksSlim,
            cape?.let { SkinRender.withCape(back, it).image() }, cape?.let { SkinRender.withElytra(back, it).image() },
        )
    }

    /** A head [head] or [localHead] already holds in memory, for the first frame. */
    fun cachedHead(skinUrl: String?, localId: String?): ImageBitmap? = when {
        localId != null -> memory.get("local-$localId")
        skinUrl != null -> textureId(skinUrl)?.let { memory.get("face-$it") }
        else -> null
    }

    /** The head of a skin in [library], with its hat layer. */
    suspend fun localHead(id: String): ImageBitmap? {
        val key = "local-$id"
        memory.get(key)?.let { return it }
        return withContext(io) {
            runCatching { decode(library.bytes(id)) }.getOrNull()?.let { SkinRender.head(it).image() }?.also { memory.put(key, it) }
        }
    }

    private suspend fun cut(url: String, kind: String, crop: (ByteArray) -> Bitmap?): ImageBitmap? {
        val id = textureId(url) ?: return null
        val key = "$kind-$id"
        memory.get(key)?.let { return it }
        return withContext(io) {
            try {
                val file = File(dir, "$key.png")
                val bitmap = if (file.isFile) {
                    BitmapFactory.decodeFile(file.path)
                } else {
                    crop(bytes(url))?.also { out ->
                        dir.mkdirs()
                        val tmp = File(dir, "$key.tmp")
                        tmp.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        tmp.renameTo(file)
                    }
                }
                bitmap?.asImageBitmap()?.also { memory.put(key, it) }
            } catch (e: IOException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }

    companion object {
        private val TEXTURE_ID = Regex("^[0-9a-f]{16,128}$")
        private val PLAYER_NAME = Regex("^[A-Za-z0-9_]{1,16}$")
        private const val LOOKUP = "https://api.minecraftservices.com/minecraft/profile/lookup/name/"
        private const val SESSION_PROFILE = "https://sessionserver.mojang.com/session/minecraft/profile/"
        private const val MAX_PROFILE_BYTES = 64 * 1024

        fun isPlayerName(text: String) = PLAYER_NAME.matches(text.trim())

        /**
         * The texture link for what the user typed: a textures.minecraft.net link or a bare texture hash. Other sites
         * are outside what the launcher may reach, so they give null.
         */
        fun textureLink(text: String): String? {
            val t = text.trim()
            if (TEXTURE_ID.matches(t)) return "https://textures.minecraft.net/texture/$t"
            val url = t.toHttpUrlOrNull() ?: return null
            if (url.host != "textures.minecraft.net" || url.pathSegments.size != 2 || url.pathSegments[0] != "texture") return null
            return textureId(t)?.let { "https://textures.minecraft.net/texture/$it" }
        }

        private fun decode(png: ByteArray): SkinPixels? {
            if (!isSkinPng(png)) return null
            val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return null
            if (bitmap.width != 64 || (bitmap.height != 64 && bitmap.height != 32)) return null
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return SkinPixels(bitmap.width, bitmap.height, argb)
        }

        private fun SkinView.bitmap(): Bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)

        private fun SkinView.image(): ImageBitmap = bitmap().asImageBitmap()

        private fun textureId(url: String): String? = url.substringAfterLast('/').takeIf { TEXTURE_ID.matches(it) }

        /** Mojang hands out http:// texture links; the network guard only lets https through. */
        private fun https(url: String) = url.toHttpUrlOrNull()?.takeIf { it.host == "textures.minecraft.net" }?.newBuilder()?.scheme("https")?.build()
    }
}

val LocalSkinTextures = staticCompositionLocalOf<SkinTextures?> { null }

/** The account's skin face with its hat layer (an offline player's from the phone's library), or its first letter while there is none. */
@Composable
fun AccountHead(account: Account, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val textures = LocalSkinTextures.current
    val offline by remember(textures, account.isOffline) {
        if (account.isOffline && textures != null) textures.library.offlineSkins else flowOf(emptyMap())
    }.collectAsState(if (account.isOffline && textures != null) null else emptyMap())
    val skins = offline
    val localId = skins?.get(account.id)
    val cached = remember(account.skinUrl, localId, textures) { textures?.cachedHead(account.skinUrl, localId) }
    var head by remember(account.skinUrl, localId, textures) { mutableStateOf(cached) }
    // The letter shows only once there is no face to load, so a face on its way doesn't flash it first.
    val nothingToLoad = textures == null || (!account.isOffline && account.skinUrl == null)
    var settled by remember(account.skinUrl, localId, textures) { mutableStateOf(cached != null || nothingToLoad) }
    LaunchedEffect(account.skinUrl, localId, textures, skins == null) {
        if (skins == null || settled) return@LaunchedEffect
        head = when {
            localId != null -> textures?.localHead(localId)
            account.isOffline -> null
            else -> account.skinUrl?.let { url -> textures?.head(url) }
        }
        settled = true
    }
    val shape = RoundedCornerShape(size / 5)
    val face = head
    if (face != null) {
        Image(face, contentDescription = null, filterQuality = FilterQuality.None, modifier = modifier.size(size).clip(shape))
    } else if (!settled) {
        Box(modifier.size(size))
    } else {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = shape,
            modifier = modifier.size(size),
        ) {
            Box(contentAlignment = Alignment.Center) {
                // Sized from the badge, not the font scale, so the letter fits at any font size.
                val letter = with(LocalDensity.current) { (size * 0.45f).toSp() }
                Text(account.username.take(1).uppercase(), style = MaterialTheme.typography.titleMedium.copy(fontSize = letter, lineHeight = letter))
            }
        }
    }
}
