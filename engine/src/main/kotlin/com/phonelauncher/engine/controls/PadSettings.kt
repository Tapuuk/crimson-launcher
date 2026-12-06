package com.phonelauncher.engine.controls

import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/** How a game controller plays: stick feel and button remaps. Remaps hold only the buttons that differ from the defaults. */
@Serializable
data class PadSettings(
    /** Right stick camera speed. */
    val lookSpeed: Float = 1f,
    val invertY: Boolean = false,
    /** Scales the left stick's dead zone and walk threshold. */
    val leftDeadzone: Float = 1f,
    val rightDeadzone: Float = 1f,
    /** Left-handed: the right stick walks and the left one turns. */
    val swapSticks: Boolean = false,
    /** In the world, Android key code to control code, over [Gamepad.worldButton]. */
    val worldMap: Map<Int, Int> = emptyMap(),
    /** On a screen with a cursor, Android key code to control code, over [Gamepad.menuButton]. */
    val menuMap: Map<Int, Int> = emptyMap(),
) {
    fun clamped() = copy(
        lookSpeed = lookSpeed.coerceIn(MIN_SPEED, MAX_SPEED),
        leftDeadzone = leftDeadzone.coerceIn(MIN_DEADZONE, MAX_DEADZONE),
        rightDeadzone = rightDeadzone.coerceIn(MIN_DEADZONE, MAX_DEADZONE),
    )

    fun world(button: Int): Int = worldMap[button] ?: Gamepad.worldButton(button)
    fun menu(button: Int): Int = menuMap[button] ?: Gamepad.menuButton(button)

    fun withWorld(button: Int, code: Int) = copy(worldMap = remap(worldMap, button, code, Gamepad::worldButton))
    fun withMenu(button: Int, code: Int) = copy(menuMap = remap(menuMap, button, code, Gamepad::menuButton))

    companion object {
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 3f
        const val MIN_DEADZONE = 0.5f
        const val MAX_DEADZONE = 2f

        private fun remap(map: Map<Int, Int>, button: Int, code: Int, default: (Int) -> Int): Map<Int, Int> =
            if (code == default(button)) map - button else map + (button to code)
    }
}

/** An instance's own controller settings; [own] off means it plays with the global ones, and [pad] is kept for when it is turned on again. */
@Serializable
data class InstancePad(val own: Boolean = false, val pad: PadSettings = PadSettings())

/**
 * Global controller settings live in [ControlSettings]; an instance's own copy lives in its game folder beside instance.json.
 * The launcher and the game process both read and write these files. A save tells listeners in the same process, so the
 * in-game panel's changes reach the running game at once.
 */
class PadSettingsStore(private val controls: ControlSettingsStore, instanceFile: () -> File?) {
    constructor(controls: ControlSettingsStore, instanceFile: File?) : this(controls, { instanceFile })

    private val instanceFile by lazy(instanceFile)

    fun global(): PadSettings = controls.load().pad

    fun setGlobal(pad: PadSettings) {
        controls.save(controls.load().copy(pad = pad.clamped()))
        notifyChanged()
    }

    /** Null without an instance. */
    fun instance(): InstancePad? {
        val f = instanceFile ?: return null
        return runCatching {
            if (f.isFile) ControlLayoutStore.json.decodeFromString(InstancePad.serializer(), f.readText()) else InstancePad()
        }.onFailure { Log.w(TAG, "Unreadable instance controller settings", it) }.getOrNull()
            ?.let { it.copy(pad = it.pad.clamped()) } ?: InstancePad()
    }

    fun setInstance(value: InstancePad) {
        val f = instanceFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(ControlLayoutStore.json.encodeToString(InstancePad.serializer(), value.copy(pad = value.pad.clamped())))
            if (!tmp.renameTo(f)) Log.w(TAG, "Could not save $f")
        }.onFailure { Log.w(TAG, "Could not save the instance controller settings", it) }
        notifyChanged()
    }

    /** What the game plays with. */
    fun effective(): PadSettings = resolve(global(), instance())

    companion object {
        private const val TAG = "PlControls"
        const val INSTANCE_FILE = "controller.json"

        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        fun resolve(global: PadSettings, instance: InstancePad?): PadSettings = if (instance?.own == true) instance.pad else global

        fun inFiles(filesDir: File, gameDir: File?) =
            PadSettingsStore(ControlSettingsStore.inFiles(filesDir), gameDir?.let { File(it, INSTANCE_FILE) })

        /** Like the other [inFiles], but resolves both folders on first use, so building it touches no disk. */
        fun inFiles(filesDir: () -> File, gameDir: () -> File?) =
            PadSettingsStore(ControlSettingsStore.inFiles(filesDir)) { gameDir()?.let { File(it, INSTANCE_FILE) } }

        /** Calls [listener] after every save in this process, on the saving thread, until the result is closed. */
        fun listen(listener: () -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners -= listener }
        }

        private fun notifyChanged() = listeners.forEach { it() }
    }
}
