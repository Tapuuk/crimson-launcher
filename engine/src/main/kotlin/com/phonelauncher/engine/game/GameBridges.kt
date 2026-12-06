package com.phonelauncher.engine.game

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.phonelauncher.engine.frames.PlHookNative

/** Called through net.kdt.pojavlaunch.ExitActivity when the engine's exit trap sees a non-zero exit. */
object GameExitBridge {
    @JvmStatic
    fun onNativeExit(code: Int, isSignal: Boolean) {
        PlHookNative.nativeWriteExit(if (isSignal) 0 else code, if (isSignal) code else 0)
    }
}

/** Clipboard and link opening for the game's GLFW and AWT bridges. */
object GameClipboard {
    @Volatile private var context: Context? = null
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        context = ctx.applicationContext
    }

    @JvmStatic
    fun copy(text: String?) {
        val ctx = context ?: return
        main.post {
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Minecraft", text.orEmpty()))
        }
    }

    @JvmStatic
    fun paste(): String? {
        val ctx = context ?: return null
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(ctx)?.toString()
    }

    @JvmStatic
    fun openLink(link: String?) {
        val ctx = context ?: return
        if (link.isNullOrBlank()) return
        main.post {
            runCatching {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
