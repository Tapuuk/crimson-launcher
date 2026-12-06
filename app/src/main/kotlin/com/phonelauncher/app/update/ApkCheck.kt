package com.phonelauncher.app.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject

/** Why a downloaded build is not installed. */
enum class Refusal { DIGEST_MISMATCH, OTHER_APP, OTHER_SIGNER, UNREADABLE, WRONG_VERSION }

data class ArchiveInfo(
    val packageName: String,
    val signers: Set<String>,
    val versionCode: Long?,
)

/** Reads signing certificates and package metadata, so the check can be faked in tests. */
interface SignerSource {
    /** The package name and SHA-256 of each signing certificate of the APK at [apk]; null when it can't be read. */
    fun archive(apk: File): Pair<String, Set<String>>?

    /** The `longVersionCode` of the APK at [apk]; null when it can't be read. */
    fun archiveVersionCode(apk: File): Long? = null

    /** Package metadata of the APK at [apk]; null when it can't be read. */
    fun archiveInfo(apk: File): ArchiveInfo? = archive(apk)?.let { (pkg, sigs) ->
        ArchiveInfo(pkg, sigs, archiveVersionCode(apk))
    }

    /** The SHA-256 of each signing certificate of this installed app. */
    fun installed(): Set<String>

    /** The `longVersionCode` of this installed app; null when unknown. */
    fun installedVersionCode(): Long? = null

    val packageName: String
}

class AndroidSignerSource @Inject constructor(@param:ApplicationContext private val context: Context) : SignerSource {
    override val packageName: String get() = context.packageName

    override fun archive(apk: File): Pair<String, Set<String>>? {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, flags()) ?: return null
        return info.packageName to signers(info)
    }

    override fun archiveVersionCode(apk: File): Long? {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return null
        return versionCode(info)
    }

    override fun archiveInfo(apk: File): ArchiveInfo? {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, flags()) ?: return null
        return ArchiveInfo(info.packageName, signers(info), versionCode(info))
    }

    override fun installed(): Set<String> = signers(context.packageManager.getPackageInfo(context.packageName, flags()))

    override fun installedVersionCode(): Long =
        versionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun flags(): Int = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            info.signatures
        }
        return sigs.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
    }
}

object ApkCheck {
    /** Null when [apk] may be installed over this app; otherwise why not. */
    fun refusal(
        apk: File,
        expectedSha256: String?,
        signers: SignerSource,
        expectedVersionCode: Long? = null,
        installedVersionCode: Long? = signers.installedVersionCode(),
    ): Refusal? {
        if (expectedSha256 != null && fileSha256(apk) != expectedSha256) return Refusal.DIGEST_MISMATCH
        val info = runCatching { signers.archiveInfo(apk) }.getOrNull() ?: return Refusal.UNREADABLE
        if (info.packageName != signers.packageName) return Refusal.OTHER_APP
        val installed = signers.installed()
        if (info.signers.isEmpty() || installed.isEmpty() || info.signers.none { it in installed }) return Refusal.OTHER_SIGNER
        val archiveCode = info.versionCode ?: return Refusal.UNREADABLE
        if (installedVersionCode != null && archiveCode <= installedVersionCode) return Refusal.WRONG_VERSION
        if (expectedVersionCode != null && archiveCode != expectedVersionCode) return Refusal.WRONG_VERSION
        return null
    }

    fun fileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }
}

internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
