package com.phonelauncher.engine.controls

import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Which half of the screen ignores touches on the game (controls there still work). */
enum class BlockedHalf { NONE, LEFT, RIGHT }

/** How the controls feel, as opposed to where they are ([ControlLayout]). Shared by every instance. */
@Serializable
data class ControlSettings(
    val longPressMs: Int = 300,
    val buttonScale: Float = 1f,
    /**
     * Tap to use and hold to break on the game itself; off by default, as the attack and use buttons do that. A
     * layout without both buttons, or with the controls hidden, gets them anyway.
     */
    val gestures: Boolean = false,
    val blockedHalf: BlockedHalf = BlockedHalf.NONE,
    /** Menus: the finger moves a cursor like a touchpad instead of the cursor jumping under it. */
    val mouseMode: Boolean = false,
    val mouseSpeed: Float = 1f,
    val cursorSize: Float = 1f,
    val gyro: Boolean = false,
    val gyroSensitivity: Float = 1f,
    val gyroSmoothing: Float = 0.5f,
    val gyroInvertX: Boolean = false,
    val gyroInvertY: Boolean = false,
    /** The global controller settings; an instance may use its own, see [PadSettingsStore]. */
    val pad: PadSettings = PadSettings(),
    /** Hide the on-screen controls while a controller or mouse is used; a touch brings them back. */
    val hideForHardware: Boolean = true,
    /** Off by default: jump, sprint, sneak, attack and interact move together, keeping their shape, to clear a scoreboard. */
    val clusterClearsScoreboard: Boolean = false,
    val version: Int = VERSION,
) {
    fun clamped() = copy(
        longPressMs = longPressMs.coerceIn(100, 1000),
        buttonScale = buttonScale.coerceIn(0.8f, 2.5f),
        mouseSpeed = mouseSpeed.coerceIn(0.25f, 3f),
        cursorSize = cursorSize.coerceIn(0.25f, 3f),
        gyroSensitivity = gyroSensitivity.coerceIn(0.25f, 3f),
        gyroSmoothing = gyroSmoothing.coerceIn(0f, 0.9f),
        pad = pad.clamped(),
    )

    companion object {
        /**
         * 2: scroll up moves the hotbar to the next slot, as in Pojav; version 1 saves meant the opposite.
         * 3: the controller settings moved into [pad]; the old single dead zone sets both sticks.
         */
        const val VERSION = 3

        fun decode(text: String): ControlSettings {
            val json = ControlLayoutStore.json
            val s = json.decodeFromString(serializer(), text)
            val raw = json.parseToJsonElement(text).jsonObject
            // Files from before the version field have none; the decoded default would hide that.
            val saved = raw["version"]?.jsonPrimitive?.intOrNull ?: 1
            if (saved >= VERSION) return s.clamped()
            val oldMap = raw["padMap"]?.jsonObject.orEmpty().mapNotNull { (k, v) ->
                val code = v.jsonPrimitive.intOrNull ?: return@mapNotNull null
                k.toIntOrNull()?.let { it to if (saved < 2) ControlKeys.flipScroll(code) else code }
            }.toMap()
            val oldDeadzone = raw["padDeadzone"]?.jsonPrimitive?.floatOrNull ?: 1f
            val pad = s.pad.copy(leftDeadzone = oldDeadzone, rightDeadzone = oldDeadzone, worldMap = oldMap)
            return s.copy(version = VERSION, pad = pad).clamped()
        }
    }
}

class ControlSettingsStore(file: () -> File) {
    constructor(file: File) : this({ file })

    private val file by lazy(file)

    fun load(): ControlSettings = runCatching {
        if (file.isFile) ControlSettings.decode(file.readText()) else null
    }.onFailure { Log.w("PlControls", "Unreadable control settings, using defaults", it) }.getOrNull() ?: ControlSettings()

    fun save(settings: ControlSettings) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(ControlLayoutStore.json.encodeToString(ControlSettings.serializer(), settings))
            if (!tmp.renameTo(file)) Log.w("PlControls", "Could not save $file")
        }.onFailure { Log.w("PlControls", "Could not save the control settings", it) }
    }

    companion object {
        fun inFiles(filesDir: File) = ControlSettingsStore(File(filesDir, "controls/settings.json"))

        fun inFiles(filesDir: () -> File) = ControlSettingsStore { File(filesDir(), "controls/settings.json") }
    }
}
