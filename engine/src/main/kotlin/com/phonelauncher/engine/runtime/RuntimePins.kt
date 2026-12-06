package com.phonelauncher.engine.runtime

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.NoMatchingRuntimeException

/**
 * One downloadable runtime archive, pinned by sha256. The arm64 runtimes are our own 16 KB builds,
 * published as release assets with .sha256 files; the 32-bit ones are AngelAuraMC releases, whose tags are
 * mutable and list no hash, so they are pinned by the sha256 GitHub reports for release assets.
 */
data class RuntimeArchive(
    val major: Int,
    val abi: Abi,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    /** The same file on other hosts, tried in order when the host before them cannot be connected to. */
    val fallbackUrls: List<String> = emptyList(),
) {
    val name: String get() = "jre$major"
}

object RuntimePins {
    /**
     * The largest xz dictionary a pinned archive may use. XZInputStream allocates the whole dictionary on the Java heap,
     * and low-end phones cap an app's heap at 48 MB.
     */
    const val MAX_XZ_DICT_BYTES = 8 shl 20

    private const val GITHUB_BASE = "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download"

    val ARM64: List<RuntimeArchive> = listOf(
        arm64(8, 28530576, "3599f70136206507424883793acfc17ca8d10b595b0c7d0a674935acc29593bc"),
        arm64(17, 26877916, "74c9e3e3b8d21e99431089c8080333cbdcf0850e3b0b12efc0038c5ed78e631f"),
        arm64(21, 28632824, "fa1d8e9693409ee7c439fd908ff96d697a8a91d3e804d1fc194c24848f7f4e51"),
        arm64(25, 37978948, "82cb395977f47ada95f9f2c8ef50a5a4f681a1b9d37f4744493edef77388ed0a"),
    )

    val ARM: List<RuntimeArchive> = listOf(
        arm(8, 27035664, "9dbee3b09af5f170e2ed9dd596bc81d0e573c88f8bf760c59c8fadbb9073d1e7"),
        arm(17, 25001168, "4a9134f1ebf6340dd855805d351712462cddab6f3c2684da7e7da10ccf06648d"),
        arm(21, 26586292, "96c297487def64666e379a9a363d9955c05b1a0b091b0cf24af88359a66f394a"),
        arm(25, 28252088, "9ae13aee9cba7b2d2d8f40965061667e876d7380d866f37a992db3eff296ffb5"),
    )

    private fun arm64(major: Int, size: Long, sha: String) =
        "jre$major-android-arm64-dict8m.tar.xz".let { file ->
            RuntimeArchive(major, Abi.ARM64_V8A, "${NetworkPolicy.RUNTIMES_BASE_URL}/$file", size, sha)
        }

    private fun arm(major: Int, size: Long, sha: String) =
        RuntimeArchive(major, Abi.ARMEABI_V7A, "$GITHUB_BASE/download_jre$major/jre$major-android-arm.tar.xz", size, sha)

    fun forAbi(abi: Abi): List<RuntimeArchive> = (ARM64 + ARM).filter { it.abi == abi }

    /** The smallest shipped major that is at least [required]; throws when none is. */
    fun select(required: Int, available: List<Int>): Int {
        val sorted = available.sorted()
        return sorted.firstOrNull { it >= required } ?: throw NoMatchingRuntimeException(required, sorted)
    }
}
