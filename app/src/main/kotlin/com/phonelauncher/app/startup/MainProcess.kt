package com.phonelauncher.app.startup

import android.app.Application
import android.os.Build
import java.io.File

/** True in the app's default process; false in `:game`, `:installer` or any other named process. */
fun Application.isMainProcess(): Boolean = isMainProcess(packageName, currentProcessName())

internal fun isMainProcess(packageName: String, processName: String?): Boolean =
    processName == null || processName == packageName

private fun currentProcessName(): String? =
    if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
    else runCatching { processNameFromCmdline(File("/proc/self/cmdline").readBytes()) }.getOrNull()

internal fun processNameFromCmdline(bytes: ByteArray): String? {
    val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
    return String(bytes, 0, end, Charsets.UTF_8).trim().ifEmpty { null }
}
