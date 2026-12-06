package com.phonelauncher.app.ui.instance.packs

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.phonelauncher.app.ui.icons.Downsample
import com.phonelauncher.app.ui.icons.ImageMemory
import java.io.File

/** Pack icons decoded at icon size and kept by file and modified time, so a refresh reads and decodes only changed packs. */
object PackIcons {
    /** Large enough for the 64 dp icon in a pack's sheet on a dense screen. */
    const val ICON_PX = 256

    private object None

    private val cache = object : LruCache<String, Any>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Any) = if (value is ImageBitmap) value.width * value.height * 4 else 1
    }

    init {
        ImageMemory.register { cache.evictAll() }
    }

    /** The icon of the pack zip or folder [pack]; does disk work, so call it off the main thread. */
    fun of(pack: File?): ImageBitmap? {
        if (pack == null) return null
        val source = if (pack.isDirectory) File(pack, "pack.png") else pack
        if (!source.isFile) return null
        val key = "${source.path}:${source.lastModified()}:${source.length()}"
        cache.get(key)?.let { return it as? ImageBitmap }
        val icon = PackFiles.iconBytes(pack)?.let { Downsample.bytes(it, ICON_PX) }?.asImageBitmap()
        cache.put(key, icon ?: None)
        return icon
    }
}
