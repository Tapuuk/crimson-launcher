package com.phonelauncher.compat

import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.core.model.CompatContext
import java.security.MessageDigest

/** Identifies the rules, scanner and setup that saved verdicts were made for. */
object CompatStamp {
    fun of(rulesFingerprint: String, ctx: CompatContext, scannerRevision: Int = JarScanner.REVISION): String {
        val enabled = ctx.installedMods.filter { it.enabled }.map { it.sha1.lowercase() }.sorted()
        val parts = listOf(
            rulesFingerprint,
            scannerRevision.toString(),
            ctx.config.renderer.id,
            ctx.config.graphicsApi.name,
            ctx.instance.minecraftVersion,
            ctx.instance.loader.name,
            enabled.joinToString(","),
        )
        return shortSha1(parts.joinToString("\n").toByteArray())
    }
}

internal fun shortSha1(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(bytes).take(8).joinToString("") { "%02x".format(it) }
