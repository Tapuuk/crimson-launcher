package com.phonelauncher.core.model

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class JavaRuntime(
    val name: String,
    val majorVersion: Int,
    val abi: Abi,
    val homeDir: String,
)

@Serializable
enum class ExitReason { NORMAL, JAVA_CRASH, NATIVE_CRASH, KILLED_BY_SYSTEM, LAUNCH_FAILED, USER_STOPPED, NO_FIRST_FRAME, HUNG }

/** Who ended a process Android reported as killed, when Android says. */
@Serializable
enum class KillCause { UNKNOWN, LOW_MEMORY, USER }

@Serializable
data class ExitInfo(
    val exitCode: Int?,
    /** POSIX signal number for native crashes and kills, e.g. 9 or 11. */
    val signal: Int?,
    val reason: ExitReason,
    val endedAtEpochMs: Long,
    val message: String? = null,
    /** Neither the game nor Android said why the process ended, as on Android 10 and older. */
    val noReason: Boolean = false,
    val killCause: KillCause = KillCause.UNKNOWN,
)

sealed interface GameState {
    data object Preparing : GameState
    data object Starting : GameState
    data class Running(val firstFrameAtNanos: Long?) : GameState
    data class Exited(val exit: ExitInfo) : GameState
}

/**
 * The frame ring buffer filled by the native present hook (eglSwapBuffers / vkQueuePresentKHR).
 * Every entry is a CLOCK_MONOTONIC timestamp in nanoseconds. Single consumer.
 */
interface FrameTimeSource {
    val capacity: Int

    /** Copies up to out.size pending timestamps in order and returns how many; never blocks. */
    fun drain(out: LongArray): Int

    /** Entries overwritten before they were drained, since the game started. */
    fun droppedCount(): Long

    /** Shares the game's latest heap reading with readers of the same frames, such as the in-game overlay. */
    fun publishHeap(usedBytes: Long, maxBytes: Long) {}

    companion object {
        const val RING_CAPACITY = 65_536
        const val DRAIN_INTERVAL_MS = 250L
    }
}

interface GameHandle {
    val state: StateFlow<GameState>
    val frames: FrameTimeSource
    val gameDir: java.io.File

    suspend fun awaitExit(): ExitInfo
    fun stop()

    /** Asks the game to print its threads' stacks to its output. Only works while the game is still loading. */
    suspend fun dumpThreads() {}

    /** Stops a game that stopped making progress, so its session records [ExitReason.HUNG] instead of a stop by the player. */
    fun stopHung() = stop()
}

interface Engine : RendererCatalog {
    /**
     * Throws when the launch can't be prepared ([NoMatchingRuntimeException] and [ProfileMismatchException] among
     * others), leaving [session] open for the caller; a game that fails to start comes back as a handle instead.
     */
    suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle

    /** Renderers this build ships, from assets/renderers.json, filtered to the phone's ABI. */
    override fun renderers(): List<RendererCapability>

    fun runtimes(): List<JavaRuntime>

    /** Bytes the runtime takes on disk. Walks the folder, so call it off the main thread. */
    fun runtimeSizeBytes(runtime: JavaRuntime): Long =
        java.io.File(runtime.homeDir).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Java versions this build can download for the phone's ABI. */
    fun runtimeDownloads(): List<RuntimeDownload> = emptyList()

    suspend fun installRuntime(major: Int, onProgress: (downloaded: Long, total: Long) -> Unit): JavaRuntime =
        throw UnsupportedOperationException()

    /**
     * Deletes a downloaded runtime; the next launch that needs it downloads it again. Returns false when it wasn't
     * installed. Throws [RuntimeInUseException] while a game or installer runs, and IOException when it can't be deleted.
     */
    suspend fun removeRuntime(major: Int): Boolean = throw UnsupportedOperationException()

    /** True while a runtime download or remove holds the runtimes; a remove asked for then would wait for it. */
    val runtimesBusy: StateFlow<Boolean> get() = NOT_BUSY

    /** The bundled runtime for a version JSON's javaVersion.majorVersion, or null with no match. */
    fun runtimeFor(javaMajorVersion: Int): JavaRuntime?

    /**
     * Runs the official Forge/NeoForge installer jar headless with [LauncherPaths.root] as its target,
     * so it writes into [LauncherPaths.versionsDir] and [LauncherPaths.librariesDir]. The vanilla
     * `versions/<mc>/` folder must already be there; the engine creates `launcher_profiles.json`.
     */
    suspend fun runLoaderInstaller(instance: Instance, installerJar: java.io.File, onLog: (String) -> Unit): Result<Unit>
}

data class RuntimeDownload(val major: Int, val sizeBytes: Long)

private val NOT_BUSY: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false)

class RuntimeInUseException : IllegalStateException("A game or installer is running")

/** The launch profile on disk is for another version or loader than the instance record; Download all rebuilds it. */
class ProfileMismatchException(val profileVersion: String, val profileLoader: Loader) :
    IllegalStateException("The installed files are for Minecraft $profileVersion ($profileLoader), not this instance's version")

class NoMatchingRuntimeException(val requiredMajor: Int, val available: List<Int>) :
    IllegalStateException("No bundled Java $requiredMajor runtime; available: $available")
