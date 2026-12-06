package com.phonelauncher.app.ui.text

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalResources
import com.phonelauncher.app.R
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.Reason

/**
 * Modules hand the UI a code plus plain-English fallback text. The code maps to a string resource
 * named reason_<code>; both the resource and the fallback use {name} placeholders filled from args.
 */
object CodeText {
    const val PREFIX = "reason_"

    fun resolve(resources: Resources, code: String, args: Map<String, String>, fallback: String, prefix: String = PREFIX, suffix: String = ""): String {
        val id = idFor(prefix + safe(code) + suffix)
        val template = if (id != 0) resources.getString(id) else fallback
        return fill(template, args)
    }

    fun safe(code: String) = code.lowercase().replace(Regex("[^a-z0-9_]"), "_")

    // Looked up on R.string rather than with getIdentifier: the applicationId and the R namespace differ.
    private fun idFor(name: String): Int = try {
        R.string::class.java.getField(name).getInt(null)
    } catch (e: ReflectiveOperationException) {
        0
    }

    fun fill(template: String, args: Map<String, String>): String =
        args.entries.fold(template) { acc, (k, v) -> acc.replace("{$k}", v) }
}

@Composable
@ReadOnlyComposable
fun codeText(code: String, args: Map<String, String>, fallback: String): String =
    CodeText.resolve(LocalResources.current, code, args, fallback)

@Composable
@ReadOnlyComposable
fun Reason.text(): String = codeText(code, args, fallbackText)

@Composable
@ReadOnlyComposable
fun CompatReason.text(): String = codeText(code, args, fallbackText)

@Composable
@ReadOnlyComposable
fun InstallProgress.stepText(): String = codeText(stepCode, emptyMap(), step)

fun Resources.megabytesText(mb: Int): String =
    if (mb >= 1024) getString(R.string.size_gb, "%.1f".format(mb / 1024.0)) else getString(R.string.size_mb, mb.toString())

@Composable
@ReadOnlyComposable
fun megabytesText(mb: Int): String = LocalResources.current.megabytesText(mb)

fun Resources.memoryWarningText(shortfall: MemoryShortfall): String =
    getString(R.string.memory_warning, megabytesText(shortfall.neededMb), megabytesText(shortfall.availableMb))

@Composable
@ReadOnlyComposable
fun memoryWarningText(shortfall: MemoryShortfall): String = LocalResources.current.memoryWarningText(shortfall)
