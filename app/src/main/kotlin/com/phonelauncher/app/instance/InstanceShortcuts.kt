package com.phonelauncher.app.instance

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.frameAndroidPath
import com.phonelauncher.app.ui.components.loaderIcon
import com.phonelauncher.app.ui.icons.PixelIcon
import com.phonelauncher.app.ui.icons.PixelIcons
import com.phonelauncher.app.ui.theme.CrimsonDark
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.Loader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/** Home screen shortcuts that start an instance's game, through [PlayShortcutActivity], which other apps can't start. */
object InstanceShortcuts {
    const val ACTION_PLAY = "com.phonelauncher.action.PLAY_INSTANCE"
    const val EXTRA_INSTANCE_ID = "instanceId"

    fun id(instanceId: String) = "instance-$instanceId"

    /** Asks the home screen to pin [instance]. False when it doesn't take pinned shortcuts. Decodes the icon, so call it off the main thread. */
    fun requestPin(context: Context, instance: Instance, icons: InstanceIconStore): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        return ShortcutManagerCompat.requestPinShortcut(context, info(context, instance, icons), null)
    }

    /** Gives a pinned shortcut the instance's new name. Decodes the icon, so call it off the main thread. */
    fun rename(context: Context, instance: Instance, icons: InstanceIconStore) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        if (manager.pinnedShortcuts.none { it.id == id(instance.id) }) return
        runCatching { ShortcutManagerCompat.updateShortcuts(context, listOf(info(context, instance, icons))) }
    }

    fun intent(context: Context, instanceId: String): Intent = Intent(ACTION_PLAY)
        .setClass(context, PlayShortcutActivity::class.java)
        .putExtra(EXTRA_INSTANCE_ID, instanceId)

    private fun info(context: Context, instance: Instance, icons: InstanceIconStore) =
        ShortcutInfoCompat.Builder(context, id(instance.id))
            .setShortLabel(instance.name)
            .setIcon(IconCompat.createWithBitmap(iconBitmap(context, instance, icons)))
            .setIntent(intent(context, instance.id))
            .build()

    /** Disables the deleted instance's pinned shortcut, so tapping it shows the system's message, and drops any dynamic one. */
    fun retire(context: Context, instanceId: String) {
        val ids = listOf(id(instanceId))
        runCatching { ShortcutManagerCompat.disableShortcuts(context, ids, context.getString(R.string.instance_shortcut_deleted)) }
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, ids) }
    }

    internal fun iconBitmap(context: Context, instance: Instance, icons: InstanceIconStore): Bitmap {
        val content = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(content)
        val fileBitmap = if (InstanceIcon.isFile(instance.icon)) {
            runCatching { BitmapFactory.decodeFile(icons.file(instance.id, instance.icon).path) }.getOrNull()
        } else {
            null
        }
        if (fileBitmap != null) {
            drawCropped(canvas, fileBitmap)
        } else {
            val pixel = PixelIcons.byKey(instance.icon)
            if (pixel != null) {
                drawPixelIcon(context, canvas, pixel)
            } else {
                drawLoaderMark(canvas, instance.loader)
            }
        }
        val framed = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val framePath = frameAndroidPath(instance.iconFrame, instance.loader, ICON_PX.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(content, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        Canvas(framed).drawPath(framePath, paint)
        content.recycle()
        return framed
    }

    private fun drawCropped(canvas: Canvas, src: Bitmap) {
        val size = ICON_PX.toFloat()
        val scale = maxOf(size / src.width, size / src.height)
        val dx = (size - src.width * scale) / 2f
        val dy = (size - src.height * scale) / 2f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        canvas.drawBitmap(src, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    private fun drawPixelIcon(context: Context, canvas: Canvas, pixel: PixelIcon) {
        canvas.drawColor(CrimsonDark.surfaceContainerHighest.toArgb())
        val small = BitmapFactory.decodeResource(
            context.resources,
            pixel.drawable,
            BitmapFactory.Options().apply { inScaled = false },
        ) ?: return
        val pad = if (pixel.isItem) (ICON_PX * 0.1f).toInt() else 0
        val dst = Rect(pad, pad, ICON_PX - pad, ICON_PX - pad)
        canvas.drawBitmap(small, null, dst, Paint().apply { isFilterBitmap = false })
    }

    private fun drawLoaderMark(canvas: Canvas, loader: Loader) {
        val (container, content) = when (loader) {
            Loader.VANILLA, Loader.NEOFORGE -> CrimsonDark.primaryContainer to CrimsonDark.onPrimaryContainer
            Loader.FABRIC -> CrimsonDark.tertiaryContainer to CrimsonDark.onTertiaryContainer
            Loader.QUILT, Loader.FORGE -> CrimsonDark.secondaryContainer to CrimsonDark.onSecondaryContainer
        }
        canvas.drawColor(container.toArgb())
        drawVector(canvas, loaderIcon(loader), ICON_PX.toFloat(), content.toArgb())
    }

    private fun drawVector(canvas: Canvas, vector: ImageVector, boxSize: Float, color: Int) {
        val markSize = boxSize * 0.5f
        val offset = (boxSize - markSize) / 2f
        val matrix = Matrix().apply {
            setScale(markSize / vector.viewportWidth, markSize / vector.viewportHeight)
            postTranslate(offset, offset)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fun drawGroup(group: VectorGroup) {
            for (node in group) {
                when (node) {
                    is VectorPath -> {
                        val path = node.pathData.toPath().asAndroidPath().apply {
                            fillType = if (node.pathFillType == PathFillType.EvenOdd) {
                                Path.FillType.EVEN_ODD
                            } else {
                                Path.FillType.WINDING
                            }
                            transform(matrix)
                        }
                        paint.color = color
                        paint.alpha = (node.fillAlpha * 255f).toInt().coerceIn(0, 255)
                        canvas.drawPath(path, paint)
                    }
                    is VectorGroup -> drawGroup(node)
                }
            }
        }
        drawGroup(vector.root)
    }

    private const val ICON_PX = 192
}

/** Keeps a pinned shortcut in step with its instance. */
interface ShortcutSync {
    /** The instance is really deleted, so its shortcut shows the system's disabled message. */
    fun retire(instanceId: String)

    /** Runs off the main thread. */
    fun renamed(instance: Instance)
}

@Module
@InstallIn(SingletonComponent::class)
object InstanceShortcutsModule {
    @Provides
    fun shortcutSync(@ApplicationContext context: Context, icons: InstanceIconStore): ShortcutSync = object : ShortcutSync {
        override fun retire(instanceId: String) = InstanceShortcuts.retire(context, instanceId)
        override fun renamed(instance: Instance) = InstanceShortcuts.rename(context, instance, icons)
    }
}
