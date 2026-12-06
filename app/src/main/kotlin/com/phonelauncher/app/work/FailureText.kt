package com.phonelauncher.app.work

import android.content.Context
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.text.CodeText
import com.phonelauncher.content.modpack.DAMAGED_PACK_CODE
import com.phonelauncher.core.model.FailureKind
import com.phonelauncher.core.model.InstallFailure

/** The plain-words parts of an [InstallFailure]: what went wrong, where it stopped and how far it got. */
object FailureText {
    private val NAMES = mapOf(
        "maven.fabricmc.net" to R.string.host_fabric_maven,
        "meta.fabricmc.net" to R.string.host_fabric_meta,
        "maven.quiltmc.org" to R.string.host_quilt_maven,
        "meta.quiltmc.org" to R.string.host_quilt_meta,
        "maven.minecraftforge.net" to R.string.host_forge_maven,
        "maven.neoforged.net" to R.string.host_neoforge_maven,
        "piston-meta.mojang.com" to R.string.host_minecraft,
        "piston-data.mojang.com" to R.string.host_minecraft,
        "launchermeta.mojang.com" to R.string.host_minecraft,
        "libraries.minecraft.net" to R.string.host_minecraft,
        "resources.download.minecraft.net" to R.string.host_minecraft,
        "api.modrinth.com" to R.string.host_modrinth,
        "cdn.modrinth.com" to R.string.host_modrinth,
        "github.com" to R.string.host_github,
        "bmclapi2.bangbang93.com" to R.string.host_mirror,
    )

    fun hostLabel(context: Context, host: String?): String {
        host ?: return context.getString(R.string.install_fail_host_any)
        val name = NAMES[host] ?: return host
        return context.getString(R.string.install_fail_host_named, host, context.getString(name))
    }

    /** Null for a failure with no network cause to explain; the caller then keeps its own message. */
    fun cause(context: Context, f: InstallFailure): String? {
        val host = hostLabel(context, f.host)
        return when (f.kind) {
            FailureKind.TIMEOUT -> if (f.attempts > 1) context.getString(R.string.install_fail_timeout, host, f.attempts) else context.getString(R.string.install_fail_timeout_once, host)
            FailureKind.UNREACHABLE -> if (f.attempts > 1) context.getString(R.string.install_fail_unreachable, host, f.attempts) else context.getString(R.string.install_fail_unreachable_once, host)
            FailureKind.DNS -> context.getString(R.string.install_fail_dns, host)
            FailureKind.TLS -> context.getString(R.string.install_fail_tls, host)
            FailureKind.RESET -> context.getString(R.string.install_fail_reset, host)
            FailureKind.SERVER -> f.httpCode?.let { context.getString(R.string.install_fail_server, host, it) }
            FailureKind.GONE -> context.getString(R.string.install_fail_gone, host)
            FailureKind.SPACE, FailureKind.DAMAGED, FailureKind.BLOCKED, FailureKind.OTHER -> null
        }
    }

    fun step(context: Context, f: InstallFailure): String? = f.stepText?.let { text ->
        val name = f.stepCode?.let { CodeText.resolve(context.resources, it, emptyMap(), text) } ?: text
        context.getString(R.string.install_fail_step, name)
    }

    /** The installer's failure [code] in the app's language, or [fallback] when there is no code. */
    fun message(context: Context, code: String?, fallback: String?): String? = when (code) {
        null -> fallback
        DAMAGED_PACK_CODE -> context.getString(R.string.incoming_modpack_damaged)
        else -> CodeText.resolve(context.resources, code, emptyMap(), fallback ?: context.getString(R.string.pack_failed))
    }

    fun progress(context: Context, f: InstallFailure): String? =
        f.totalFiles?.takeIf { it > 0 }?.let { context.getString(R.string.install_fail_progress, f.doneFiles, it) }
}
