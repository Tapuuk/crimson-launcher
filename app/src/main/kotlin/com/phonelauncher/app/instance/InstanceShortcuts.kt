package com.phonelauncher.app.instance

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.phonelauncher.app.ui.icons.PixelIcons
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.app.R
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

    private fun iconBitmap(context: Context, instance: Instance, icons: InstanceIconStore): Bitmap {
        if (InstanceIcon.isFile(instance.icon)) {
            runCatching { BitmapFactory.decodeFile(icons.file(instance.id, instance.icon).path) }.getOrNull()?.let { return it }
        }
        val pixel = PixelIcons.byKey(instance.icon) ?: PixelIcons.all.first()
        val small = BitmapFactory.decodeResource(
            context.resources,
            pixel.drawable,
            BitmapFactory.Options().apply { inScaled = false },
        )
        return Bitmap.createScaledBitmap(small, ICON_PX, ICON_PX, false)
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
