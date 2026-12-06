package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.GrabListener
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Lets tests load CallbackBridge without its native library; the game's grab state stays off. */
@Implements(className = "org.lwjgl.glfw.CallbackBridge", isInAndroidSdk = false)
class ShadowCallbackBridge {
    companion object {
        @Suppress("FunctionName")
        @JvmStatic @Implementation
        fun __staticInitializer__() {}

        @JvmStatic @Implementation
        fun addGrabListener(@Suppress("UNUSED_PARAMETER") listener: GrabListener) {}

        @JvmStatic @Implementation
        fun removeGrabListener(@Suppress("UNUSED_PARAMETER") listener: GrabListener) {}

        @JvmStatic @Implementation
        fun nativeSendCursorPos(@Suppress("UNUSED_PARAMETER") x: Float, @Suppress("UNUSED_PARAMETER") y: Float) {}

        @JvmStatic @Implementation
        fun nativeSendMouseButton(
            @Suppress("UNUSED_PARAMETER") button: Int,
            @Suppress("UNUSED_PARAMETER") action: Int,
            @Suppress("UNUSED_PARAMETER") mods: Int,
        ) {}
    }
}
