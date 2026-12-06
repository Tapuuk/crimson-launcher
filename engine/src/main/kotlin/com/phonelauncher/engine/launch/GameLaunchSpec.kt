package com.phonelauncher.engine.launch

import com.phonelauncher.core.model.DisplayConfig
import com.phonelauncher.core.model.RendererId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Everything the `:game` process needs, written by the launcher to `<channel dir>/launch.json`.
 * Holds no access token: the launcher hands that to GameService over binder, and the game JVM reads it from a pipe.
 */
@Serializable
data class GameLaunchSpec(
    val schemaVersion: Int = 1,
    val instanceId: String,
    val minecraftVersion: String,
    val renderer: RendererId,
    val rendererLibrary: String,
    val eglLibrary: String,
    val argv: List<String>,
    val env: Map<String, String>,
    val runtimeHome: String,
    val jvmLibDir: String,
    val ldLibraryPath: String,
    val nativeLibDir: String,
    val gameDir: String,
    val sessionDir: String,
    val channelDir: String,
    /** options.txt values to write before start, besides the window size. */
    val options: Map<String, String> = emptyMap(),
    /** options.txt keys to take out before start. */
    val removedOptions: List<String> = emptyList(),
    /** options.txt values to write only where the file has no line for the key, such as the keys that skip first-start screens. */
    val optionsIfMissing: Map<String, String> = emptyMap(),
    /** The max FPS marker to leave once options.txt is written, or none to leave it alone. */
    val maxFpsMarker: MarkerUpdate? = null,
    /** Path of the SessionStart JSON for the in-game recorder, when the launcher could build one. */
    val sessionStartFile: String? = null,
    val scaleFactor: Float = 1f,
    val display: DisplayConfig = DisplayConfig(),
    /** The instance's saved controls layout; null uses the default one. */
    val controlsLayout: String? = null,
    /** Input reaches the game's GLFW callbacks from glfwPollEvents on the thread that polls, as GLFW delivers it. */
    val queuedInput: Boolean = false,
) {
    companion object {
        const val FILE_NAME = "launch.json"
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        const val CLAIMED_FILE_NAME = "launch.claimed"

        fun read(channelDir: File): GameLaunchSpec = json.decodeFromString(serializer(), File(channelDir, FILE_NAME).readText())

        /**
         * Reads the spec and renames it to [CLAIMED_FILE_NAME], so a launch starts at most once. Null when the spec
         * is gone, because it was already claimed or the launch was cleaned up.
         */
        fun claim(channelDir: File): GameLaunchSpec? {
            val claimed = File(channelDir, CLAIMED_FILE_NAME)
            if (!File(channelDir, FILE_NAME).renameTo(claimed)) return null
            return json.decodeFromString(serializer(), claimed.readText())
        }
    }

    /** A copy that makes [plan]'s options.txt change and then updates [markerFile] to match. */
    fun withMaxFps(plan: MaxFpsOption.Plan?, markerFile: File): GameLaunchSpec = if (plan == null) this else copy(
        options = options + plan.options,
        removedOptions = plan.removed,
        maxFpsMarker = MarkerUpdate(markerFile.absolutePath, plan.marker?.encode()),
    )

    /**
     * The game process's options.txt write before start: the window size, [options] and [removedOptions]. The max FPS
     * marker changes only after that, so a launch that never gets here keeps the player's value on record.
     */
    fun writeOptions(width: Int, height: Int) {
        val updates = LinkedHashMap<String, String>()
        updates["fullscreen"] = "false"
        updates["overrideWidth"] = width.toString()
        updates["overrideHeight"] = height.toString()
        updates.putAll(options)
        OptionsTxt.write(File(gameDir), updates, removedOptions.toSet(), optionsIfMissing)
        if (ForgeSplash.applies(argv)) ForgeSplash.turnOff(File(gameDir))
        maxFpsMarker?.let { m ->
            val marker = File(m.file)
            if (m.text != null) marker.apply { parentFile?.mkdirs() }.writeText(m.text) else marker.delete()
        }
    }

    /** A marker file and its new contents, null to delete it. */
    @Serializable
    data class MarkerUpdate(val file: String, val text: String?)

    fun write() {
        val f = File(channelDir, FILE_NAME)
        val tmp = File(channelDir, "$FILE_NAME.tmp")
        tmp.writeText(json.encodeToString(serializer(), this))
        if (!tmp.renameTo(f)) throw java.io.IOException("Could not write $f")
    }
}

/** Files shared by the launcher and the `:game` process for one launch. */
class GameChannel(val dir: File) {
    val ring get() = File(dir, "frames.ring")
    val exitFile get() = File(dir, "exit")
    val crashFile get() = File(dir, "native-crash.txt")
    val sessionClosed get() = File(dir, "session-closed")
    val log get() = File(dir, "latestlog.txt")
    /** Written by the game window when the player quits from its menu. */
    val stopRequest get() = File(dir, "stop-requested")
    /** Libraries loaded in 16 KB compat mode that the frame and exit hooks leave alone, one per line. */
    val compatLibs get() = File(dir, "compat-libs")
    /** Created when the launcher gives up on a game; the game JVM's boot class prints every thread's stack and deletes it. */
    val threadDumpRequest get() = File(dir, THREAD_DUMP_REQUEST)
    /** When this file exists the game JVM stops watching for [threadDumpRequest]. Named as Boot expects. */
    val threadDumpDone get() = File(dir, "$THREAD_DUMP_REQUEST.done")

    companion object {
        const val THREAD_DUMP_REQUEST = "thread-dump"
    }
}
