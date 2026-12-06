package com.phonelauncher.app.update

import android.content.Intent
import java.io.File

class FakeSigners(
    var archive: Pair<String, Set<String>>? = "com.phonelauncher" to setOf("key"),
    var installed: Set<String> = setOf("key"),
    var archiveVersionCode: Long? = 1300L,
    var installedVersionCode: Long? = 1296L,
) : SignerSource {
    override val packageName = "com.phonelauncher"
    override fun archive(apk: File) = archive
    override fun archiveVersionCode(apk: File) = archiveVersionCode
    override fun installed() = installed
    override fun installedVersionCode() = installedVersionCode
}

class FakeInstaller(var allowed: Boolean = true) : ApkInstaller {
    val installed = mutableListOf<ByteArray>()
    var abandoned = 0
    override fun allowed() = allowed
    override fun permissionIntent(): Intent = throw UnsupportedOperationException()
    override fun install(apk: File) {
        installed += apk.readBytes()
    }
    override fun abandon() {
        abandoned++
    }
}

class MemoryStore(
    override var lastCheckMs: Long = 0,
    override var dismissedCode: Int = 0,
    override var cachedUpdate: AppUpdate? = null,
) : UpdateStore
