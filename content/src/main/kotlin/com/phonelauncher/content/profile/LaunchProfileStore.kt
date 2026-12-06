package com.phonelauncher.content.profile

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores one profile per instance at `<instancesDir>/<instanceId>/launch-profile.json`, the one the engine starts.
 * While a mod such as lwjgl3ify swaps in its own profile, the installed one waits in [BASE_FILE_NAME].
 */
@Singleton
class LaunchProfileStore @Inject constructor(
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun file(instanceId: String): File = File(File(paths.instancesDir, instanceId), LaunchProfile.FILE_NAME)

    fun baseFile(instanceId: String): File = File(File(paths.instancesDir, instanceId), BASE_FILE_NAME)

    /** Saves a freshly installed profile; it replaces any swapped-in one. */
    suspend fun save(instanceId: String, profile: LaunchProfile) = withContext(io) {
        write(file(instanceId), profile)
        baseFile(instanceId).delete()
    }

    suspend fun load(instanceId: String): LaunchProfile? = withContext(io) { read(file(instanceId)) }

    suspend fun loadBase(instanceId: String): LaunchProfile? = withContext(io) { read(baseFile(instanceId)) }

    /** Makes [active] the launch profile, keeping [base] as the one to go back to unless one is kept already. */
    suspend fun swap(instanceId: String, base: LaunchProfile, active: LaunchProfile) = withContext(io) {
        if (!baseFile(instanceId).isFile) write(baseFile(instanceId), base)
        write(file(instanceId), active)
    }

    /** Puts the kept profile back; null when nothing was swapped in. */
    suspend fun restore(instanceId: String): LaunchProfile? = withContext(io) {
        val base = read(baseFile(instanceId)) ?: return@withContext null
        write(file(instanceId), base)
        baseFile(instanceId).delete()
        base
    }

    private fun write(f: File, profile: LaunchProfile) =
        AtomicFiles.write(f, ContentJson.encodeToString(LaunchProfile.serializer(), profile))

    private fun read(f: File): LaunchProfile? =
        if (!f.isFile) null else ContentJson.decodeFromString(LaunchProfile.serializer(), f.readText())

    companion object {
        const val BASE_FILE_NAME = "launch-profile.base.json"
    }
}
