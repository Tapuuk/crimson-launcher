package com.phonelauncher.core.storage

import com.phonelauncher.core.model.IoDispatcher
import android.content.Context
import com.phonelauncher.core.model.LauncherPaths
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Folder layout, all under `<filesDir>/game`:
 *
 * ```
 * <root>/instances/<id>/          game dir (the .minecraft equivalent), with mods/ inside
 * <root>/sessions/<instanceId>/   diagnostics sessions
 * <root>/runtimes                 Java runtimes
 * <root>/libraries                shared by every instance
 * <root>/assets                   shared by every instance
 * <root>/versions                 shared by every instance
 * <root>/cache
 * <root>/trash                    folders that could not be deleted yet
 * ```
 *
 * Runtimes, native libraries and the JVM's tmp dir must be in internal storage: the app's linker
 * namespace refuses to load .so files from app-specific external storage (checked on API 26 and 37),
 * and API 37 also refuses a .so that is still writable, so mark one read-only before loading it.
 * Game data sits beside them so there is one place to manage.
 *
 * The getters do no disk work; call [ensureCreated] once before relying on the folders existing.
 */
@Singleton
class LauncherPathsImpl internal constructor(
    private val filesDir: () -> File,
    private val io: CoroutineDispatcher,
) : LauncherPaths {

    // Context.getFilesDir() is this same path but also checks and creates the folder on disk, which stalls the main
    // thread when the graph is built there; ensureCreated() makes the folders instead.
    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher) :
        this({ File(context.applicationInfo.dataDir, "files") }, io)

    override val root: File by lazy { File(filesDir(), "game") }
    override val instancesDir: File by lazy { File(root, "instances") }
    override val sessionsDir: File by lazy { File(root, "sessions") }
    override val runtimesDir: File by lazy { File(root, "runtimes") }
    override val librariesDir: File by lazy { File(root, "libraries") }
    override val assetsDir: File by lazy { File(root, "assets") }
    override val versionsDir: File by lazy { File(root, "versions") }
    override val cacheDir: File by lazy { File(root, "cache") }
    val trashDir: File by lazy { File(root, "trash") }

    override fun gameDir(instanceId: String): File = File(instancesDir, checkId(instanceId))

    override fun modsDir(instanceId: String): File = File(gameDir(instanceId), "mods")

    override fun sessionsDir(instanceId: String): File = File(sessionsDir, checkId(instanceId))

    override suspend fun ensureCreated(): Unit = withContext(io) {
        for (dir in listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir)) {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create $dir")
        }
    }

    private fun checkId(id: String): String {
        require(id.isNotEmpty() && id != "." && id != ".." && id.all { it.isLetterOrDigit() || it in "-_." }) {
            "Invalid instance id: $id"
        }
        return id
    }
}
