package com.phonelauncher.app.ui.icons

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.components.LoaderArt
import com.phonelauncher.app.ui.components.instanceFrameShape
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private val FileIconCache = LruCache<String, ImageBitmap>(64).also { cache -> ImageMemory.register { cache.evictAll() } }
private val PixelIconCache = ConcurrentHashMap<String, ImageBitmap>()

/** Resolves an instance's icon file by instance id and icon key; the app root provides the real one. */
val LocalInstanceIconFile = staticCompositionLocalOf<(String, String) -> File?> { { _, _ -> null } }

fun evictCachedIcon(key: String, instanceIds: Collection<String> = emptyList()) {
    FileIconCache.remove(key)
    if (instanceIds.isNotEmpty()) {
        for (cachedKey in FileIconCache.snapshot().keys) {
            if (instanceIds.any { cachedKey.startsWith("$it:") }) FileIconCache.remove(cachedKey)
        }
    }
}

@VisibleForTesting
internal fun putCachedIconForTest(cacheKey: String, image: ImageBitmap) {
    FileIconCache.put(cacheKey, image)
}

@VisibleForTesting
internal fun isIconCachedForTest(cacheKey: String): Boolean = FileIconCache.get(cacheKey) != null

fun iconShape(size: Dp) = RoundedCornerShape(size * 0.28f)

/** The instance's icon: a built-in pixel icon, its own image, or the loader's art, clipped into its Material 3 frame. */
@Composable
fun InstanceIconView(instance: Instance, size: Dp, modifier: Modifier = Modifier) {
    InstanceIconView(instance.id, instance.icon, instance.loader, size, modifier, instance.iconFrame)
}

@Composable
fun InstanceIconView(
    instanceId: String,
    key: String,
    loader: Loader,
    size: Dp,
    modifier: Modifier = Modifier,
    frame: IconFrame? = null,
) {
    val shape = instanceFrameShape(frame, loader, size)
    if (InstanceIcon.isFile(key)) {
        val cacheKey = if (InstanceIcon.savedId(key) != null) key else "$instanceId:$key"
        val cached = FileIconCache.get(cacheKey)
        if (cached != null) {
            Image(
                cached,
                null,
                contentScale = ContentScale.Crop,
                modifier = modifier
                    .size(size)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
            return
        }
        val file = LocalInstanceIconFile.current(instanceId, key)
        val image by produceState<Any>(Loading, file, cacheKey) {
            value = FileIconCache.get(cacheKey) ?: file?.let { f ->
                withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull()
                }?.also { FileIconCache.put(cacheKey, it) }
            } ?: Missing
        }
        when (val img = image) {
            is ImageBitmap -> {
                Image(
                    img,
                    null,
                    contentScale = ContentScale.Crop,
                    modifier = modifier
                        .size(size)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
                return
            }
            Loading -> {
                Box(modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
                return
            }
        }
    }
    val pixel = PixelIcons.byKey(key)
    if (pixel != null) PixelIconTile(pixel, size, modifier, shape) else LoaderArt(loader, modifier, size, frame = frame)
}

@Composable
fun PixelIconTile(icon: PixelIcon, size: Dp, modifier: Modifier = Modifier, shape: Shape = iconShape(size)) {
    val resources = LocalContext.current.resources
    val image = remember(icon.key) { pixelBitmap(resources, icon) }
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(if (icon.isItem) size * 0.1f else 0.dp),
    ) {
        Canvas(Modifier.size(if (icon.isItem) size * 0.8f else size)) {
            val side = this.size.minDimension.toInt()
            drawImage(image, dstOffset = IntOffset.Zero, dstSize = IntSize(side, side), filterQuality = FilterQuality.None)
        }
    }
}

private fun pixelBitmap(resources: Resources, icon: PixelIcon): ImageBitmap =
    PixelIconCache.getOrPut(icon.key) {
        BitmapFactory.decodeResource(
            resources,
            icon.drawable,
            BitmapFactory.Options().apply { inScaled = false },
        ).asImageBitmap()
    }

private object Loading
private object Missing
