package com.phonelauncher.app.ui.settings.skins

import android.graphics.Bitmap
import com.phonelauncher.app.ui.components.SkinTextures
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.Dispatchers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream

const val TEXTURE = "http://textures.minecraft.net/texture/"
const val HASH = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b"

/** A real PNG skin; needs Robolectric's native graphics. */
fun skinPng(height: Int = 64, fill: (x: Int, y: Int) -> Int = { _, _ -> 0xFF336699.toInt() }): ByteArray {
    val bitmap = Bitmap.createBitmap(64, height, Bitmap.Config.ARGB_8888)
    for (y in 0 until height) for (x in 0 until 64) bitmap.setPixel(x, y, fill(x, y))
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}

/** Answers every request with [answer] instead of the network, and counts them. */
class FakeTextureHost(var answer: (Request) -> Response = { error("no network in this test") }) {
    val requests = mutableListOf<Request>()

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        requests += chain.request()
        answer(chain.request())
    }).build()

    fun textures(paths: LauncherPaths) = SkinTextures(client, paths, SkinLibrary(paths, Dispatchers.Unconfined), Dispatchers.Unconfined)

    companion object {
        fun reply(request: Request, code: Int, body: ByteArray = ByteArray(0)): Response = Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(code).message("HTTP $code")
            .body(body.toResponseBody()).build()
    }
}
