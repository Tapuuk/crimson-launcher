package com.phonelauncher.app

import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream

/** Saves screenshots to /data/local/tmp/l-shots through the shell, so they survive the test APK being uninstalled. */
object Shots {
    const val DIR = "/data/local/tmp/l-shots"

    fun save(name: String, bitmap: Bitmap) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.executeShellCommand("mkdir -p $DIR").close()
        val fds = ui.executeShellCommandRw("tee $DIR/$name.png")
        val drain = Thread { ParcelFileDescriptor.AutoCloseInputStream(fds[0]).use { it.readBytes() } }.apply { start() }
        ParcelFileDescriptor.AutoCloseOutputStream(fds[1]).use { it.write(png) }
        drain.join(10_000)
        Log.i("Shots", "saved $DIR/$name.png")
    }
}
