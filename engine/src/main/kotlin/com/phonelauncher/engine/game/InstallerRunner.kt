package com.phonelauncher.engine.game

import android.app.Application
import android.util.Log
import com.phonelauncher.engine.frames.PlHookNative
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.launch.RuntimePlaceholders
import net.kdt.pojavlaunch.utils.JREUtils
import java.io.File

internal object InstallerRunner {
    fun run(app: Application, channelDir: File) {
        val channel = GameChannel(channelDir)
        try {
            val spec = GameLaunchSpec.read(channelDir)
            GameRunner.beginLog(channel.log)
            val values = mapOf(
                RuntimePlaceholders.WINDOW_WIDTH to "720",
                RuntimePlaceholders.WINDOW_HEIGHT to "600",
                RuntimePlaceholders.ACCESS_TOKEN to "0",
            )
            GameRunner.prepareJvm(app, spec, values)
            JREUtils.chdir(spec.gameDir)
            val code = PlHookNative.nativeLaunchJvm(spec.argv.map { RuntimePlaceholders.fill(it, values) }.toTypedArray())
            PlHookNative.nativeWriteExit(code, 0)
        } catch (t: Throwable) {
            Log.e("PlInstaller", "Installer launch failed", t)
            GameRunner.writeLaunchFailure(channel, t.toString())
        }
        Runtime.getRuntime().halt(0)
    }
}
