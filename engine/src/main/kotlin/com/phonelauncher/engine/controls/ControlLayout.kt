package com.phonelauncher.engine.controls

import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min

/** The on-screen controls: which buttons exist, where they sit, and how the game area reacts to touch. */
@Serializable
data class ControlLayout(
    val version: Int = VERSION,
    val buttons: List<ControlButton> = emptyList(),
    /** Multiplies how far the camera turns per pixel dragged. */
    val lookSpeed: Float = 1f,
    /** Hides every control but the controls menu button; touch on the game keeps working. */
    val hidden: Boolean = false,
    /** What the player calls a saved layout; empty for the default one. */
    val name: String = "",
) {
    /**
     * The layout made safe to show and save: controls with non-finite numbers dropped, sizes and opacity in range,
     * ids unique, at most [MAX_BUTTONS] of them, and a controls menu button in game and in menus so the player can always reach the menu.
     */
    fun normalized(): ControlLayout {
        val seen = HashSet<String>()
        val next = HashMap<String, Int>()
        val kept = buttons.asSequence().filter { b -> listOf(b.x, b.y, b.width, b.height, b.opacity).all { it.isFinite() } }.take(MAX_BUTTONS)
        val out = kept.map { b ->
            var id = b.id
            while (!seen.add(id)) {
                val n = next[b.id] ?: 2
                next[b.id] = n + 1
                id = "${b.id}-$n"
            }
            val w = b.width.coerceIn(ControlsView.MIN_SIZE, ControlsView.MAX_SIZE)
            b.copy(
                id = id,
                width = w,
                height = if (b.kind == ControlKind.JOYSTICK) w else b.height.coerceIn(ControlsView.MIN_SIZE, ControlsView.MAX_SIZE),
                opacity = b.opacity.coerceIn(0.1f, 1f),
            )
        }.toMutableList()
        val menuIn = { inGame: Boolean -> { c: ControlButton -> ControlKeys.MENU in c.keys && if (inGame) c.showInGame else c.showInMenus } }
        for (needed in listOf(menuIn(true), menuIn(false), { c: ControlButton -> c.kind == ControlKind.OVERLAY })) {
            if (out.any(needed)) continue
            val b = DefaultLayout.layout.buttons.first(needed)
            out += if (b.id in seen) b.copy(id = b.id + "-default") else b
        }
        return copy(buttons = out, lookSpeed = lookSpeed.takeIf { it.isFinite() }?.coerceIn(0.2f, 3f) ?: 1f)
    }

    /** The controls menu button shown in game or, when [inGame] is false, in menus. */
    fun menuButton(inGame: Boolean): ControlButton? = buttons.firstOrNull { ControlKeys.MENU in it.keys && if (inGame) it.showInGame else it.showInMenus }

    /** Whether a controls menu button shows both in game and in menus, so the player can always reach the menu. */
    val reachesMenu: Boolean
        get() = menuButton(inGame = true) != null && menuButton(inGame = false) != null

    /**
     * [b] shown in the next of game only, menus only and both, skipping a choice that would leave no controls menu
     * button in game or in menus; null when only the current one keeps it.
     */
    fun nextShowIn(b: ControlButton): ControlButton? {
        val order = listOf(true to false, false to true, true to true)
        val at = order.indexOf(b.showInGame to b.showInMenus).coerceAtLeast(0)
        for (step in 1 until order.size) {
            val (game, menus) = order[(at + step) % order.size]
            val next = b.copy(showInGame = game, showInMenus = menus)
            if (copy(buttons = buttons.map { if (it.id == b.id) next else it }).reachesMenu) return next
        }
        return null
    }

    /** Whether the game shows buttons for both attacking and using; without them a tap or hold on the game does it. */
    val hasAttackAndUse: Boolean
        get() = !hidden && listOf(ControlKeys.MOUSE_LEFT, ControlKeys.MOUSE_RIGHT).all { k -> buttons.any { it.showInGame && k in it.keys } }

    /**
     * The scale controls are drawn at for a player's [scale] on a [w] × [h] dp screen. Sizes and offsets scale
     * together so the gaps between controls grow with them. Below [REFERENCE_HEIGHT] dp tall the controls shrink
     * with the screen, and the scale stops where a control would leave the screen.
     */
    fun fitScale(scale: Float, w: Float, h: Float): Float {
        var s = scale * min(1f, h / REFERENCE_HEIGHT)
        for (b in buttons) {
            if (b.kind == ControlKind.OVERLAY || b.hotbar) continue
            s = min(s, room(b.alignX, b.x, b.width, w))
            s = min(s, room(b.alignY, b.y, b.height, h))
        }
        return s
    }

    private fun room(a: Align, offset: Float, size: Float, extent: Float): Float {
        val need = if (a == Align.CENTER) abs(offset) + size / 2f else offset + size
        val have = if (a == Align.CENTER) extent / 2f else extent
        return if (need > 0f) have / need else Float.MAX_VALUE
    }

    /**
     * Version 1 sent scroll up as +1, which moves the hotbar back a slot; version 2 follows Pojav, where it moves on.
     * Before version 5 the sprint button held while pressed; it now toggles.
     * Version 7 keeps only the Shift toggle for menus along the bottom-left edge and removes the extra v6 shortcuts.
     * Version 8 adds [ControlButton.shape]; older buttons keep the square they were drawn as.
     * Version 9 moves the default menu-only top-right buttons inward from the screen corner.
     */
    fun migrated(): ControlLayout {
        if (version >= VERSION) return this
        val migrated = buttons.mapNotNull { b ->
            if (version < 7 && b.id in REMOVED_V6_SHORTCUTS) return@mapNotNull null
            var m = if (version < 2) b.copy(keys = b.keys.map(ControlKeys::flipScroll)) else b
            if (version < 5 && m.id == "sprint") m = m.copy(toggle = true)
            if (version < 7 && m.id == "menu-shift" && m.width == 34f && m.height == 34f && m.x == 10f && m.y == 158f && m.label == null) {
                m = DefaultLayout.MENU_SHIFT
            }
            if (version < 9) {
                V9_MENU_CORNER_SHIFTS[m.id]?.let { (oldX, newX) ->
                    if (m.alignX == Align.END && m.alignY == Align.START && m.x == oldX && m.y == 4f && m.width == DefaultLayout.MENU && m.height == DefaultLayout.MENU) {
                        m = m.copy(x = newX)
                    }
                }
            }
            m
        }.toMutableList()
        if (version < 7 && migrated.none { it.id == DefaultLayout.MENU_SHIFT.id }) {
            migrated += DefaultLayout.MENU_SHIFT
        }
        return copy(version = VERSION, buttons = migrated)
    }

    companion object {
        const val VERSION = 9

        /** More than any real layout has; a file with more is cut short so it can't stall loading. */
        const val MAX_BUTTONS = 200
        const val REFERENCE_HEIGHT = 360f
        private val REMOVED_V6_SHORTCUTS = setOf("menu-ctrl", "menu-drop", "menu-offhand", "menu-pick")
        private val V9_MENU_CORNER_SHIFTS = mapOf(
            "controls-menus" to (8f to 40f),
            "keyboard" to (48f to 80f),
            "back" to (88f to 120f),
        )
    }
}

enum class Align { START, CENTER, END }

/** A button's outline; [SQUARE] is the block with cut corners. */
enum class ButtonShape { SQUARE, ROUNDED, CIRCLE }

/** [OVERLAY] is the FPS overlay's spot: only the editor shows it, and it is moved, not resized. */
enum class ControlKind { BUTTON, JOYSTICK, OVERLAY }

/**
 * One control. It is anchored to a screen edge or the center on each axis, [x] and [y] dp in from that edge
 * (or off the center), so a layout keeps its shape on any screen. Sizes are in dp.
 */
@Serializable
data class ControlButton(
    val id: String,
    val keys: List<Int> = emptyList(),
    val kind: ControlKind = ControlKind.BUTTON,
    val alignX: Align = Align.START,
    val alignY: Align = Align.END,
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 56f,
    val height: Float = 56f,
    val opacity: Float = DEFAULT_OPACITY,
    /** Press once to hold the keys down, again to let go. */
    val toggle: Boolean = false,
    val showInGame: Boolean = true,
    val showInMenus: Boolean = false,
    /** Text shown instead of the key's icon or name; imported layouts carry their own. */
    val label: String? = null,
    /** A drag that starts on this control also turns the camera while the control stays held. */
    val passThrough: Boolean = false,
    /**
     * Joysticks: letting go while pushed past the edge, straight ahead, keeps walking forward until the joystick
     * is touched again.
     */
    val forwardLock: Boolean = false,
    /**
     * Sits just right of Minecraft's hotbar, [x] dp from its end, as tall as the hotbar; [y] and the size are
     * ignored until the control is moved or resized in the editor.
     */
    val hotbar: Boolean = false,
    /**
     * A finger that slides off this button lets go of it and presses the next swipeable button it slides onto, as
     * with a row of movement keys. Toggles don't swipe.
     */
    val swipeable: Boolean = false,
    /**
     * Moves out of the way of Minecraft's toasts and scoreboard where it would cover them (see [HudRoom]), and stays
     * put otherwise. Moving or resizing the control in the editor turns this off, so it stays where the player put it.
     */
    val clearsHud: Boolean = false,
    /** The button's face as 0xRRGGBB; null keeps the default grey. Opacity stays separate. */
    val color: Int? = null,
    val shape: ButtonShape = ButtonShape.SQUARE,
) {
    /** Left and top edges in px within a [w] × [h] px area. */
    fun left(w: Float, density: Float): Float = place(alignX, x * density, width * density, w)
    fun top(h: Float, density: Float): Float = place(alignY, y * density, height * density, h)

    /** This control moved so its top-left corner lands at ([left], [top]) px, anchored to the nearest edge. */
    fun movedTo(left: Float, top: Float, w: Float, h: Float, density: Float): ControlButton {
        val pw = width * density
        val ph = height * density
        val ax = nearest(left, pw, w)
        val ay = nearest(top, ph, h)
        return copy(alignX = ax, alignY = ay, x = offset(ax, left, pw, w) / density, y = offset(ay, top, ph, h) / density)
    }

    companion object {
        const val DEFAULT_OPACITY = 0.7f

        private fun place(a: Align, off: Float, size: Float, screen: Float): Float = when (a) {
            Align.START -> off
            Align.CENTER -> (screen - size) / 2f + off
            Align.END -> screen - size - off
        }

        private fun nearest(pos: Float, size: Float, screen: Float): Align {
            val center = pos + size / 2f
            return when {
                center < screen / 3f -> Align.START
                center > screen * 2f / 3f -> Align.END
                else -> Align.CENTER
            }
        }

        private fun offset(a: Align, pos: Float, size: Float, screen: Float): Float = when (a) {
            Align.START -> pos
            Align.CENTER -> pos - (screen - size) / 2f
            Align.END -> screen - size - pos
        }
    }
}

/**
 * Bedrock's touch layout in its crosshair mode, measured on phone screenshots and set
 * in dp for a screen about 400 dp tall: the joystick bottom left; jump, sneak and interact in the outer right column
 * with sprint and attack in the inner one, half a row lower; perspective, chat and pause at the top center; the
 * inventory "…" past the end of the hotbar. Ours adds a controls menu button at the end of the top row in game and,
 * in menus, the controls menu, the keyboard and a back button at the top right, and the FPS overlay's spot at the
 * top left, which Bedrock leaves free. Nothing sits at the center, where the game draws its crosshair.
 *
 * Java draws its scoreboard at the middle of the right edge and its toasts at the top right, under any control
 * there. The top row and the joystick move out of their way where they would cover them ([HudRoom]); the right-hand
 * cluster stays on Bedrock's spots unless the player turns on [ControlSettings.clusterClearsScoreboard]. In menus the
 * buttons at the top right keep beside Minecraft's own top row, and those with no room there hide.
 */
object DefaultLayout {
    const val BUTTON = 54f

    /** Bedrock's top row: about 0.07 of a phone's height, a little more apart; each still takes a 48 dp touch. */
    const val TOP = 27f
    const val TOP_PITCH = 29f
    const val MENU = 32f

    /** Bedrock's right-hand cluster, which keeps its zig-zag: [HudRoom] never moves these one by one. */
    val CLUSTER = setOf("jump", "sprint", "sneak", "attack", "use")

    private fun b(
        id: String, key: Int, ax: Align, ay: Align, x: Float, y: Float, size: Float = BUTTON,
        toggle: Boolean = false, inGame: Boolean = true, inMenus: Boolean = false, passThrough: Boolean = false, clearsHud: Boolean = inGame,
    ) = ControlButton(
        id, listOf(key), ControlKind.BUTTON, ax, ay, x, y, size, size, toggle = toggle, showInGame = inGame, showInMenus = inMenus,
        passThrough = passThrough, clearsHud = clearsHud,
    )

    /** Shift toggle shown along the bottom-left edge in menus for shift-clicking in inventories and grids. */
    val MENU_SHIFT: ControlButton = b(
        "menu-shift", K.GLFW_KEY_LEFT_SHIFT.toInt(), Align.START, Align.END, 14f, 44f,
        size = 64f, toggle = true, inGame = false, inMenus = true, clearsHud = false,
    ).copy(height = 44f, label = "Shift")

    val layout: ControlLayout = ControlLayout(
        buttons = listOf(
            ControlButton("move", emptyList(), ControlKind.JOYSTICK, Align.START, Align.END, 72f, 92f, 120f, 120f, clearsHud = true),
            b("jump", K.GLFW_KEY_SPACE.toInt(), Align.END, Align.END, 42f, 213f, passThrough = true),
            b("sprint", K.GLFW_KEY_LEFT_CONTROL.toInt(), Align.END, Align.END, 133f, 173f, toggle = true, passThrough = true),
            b("sneak", K.GLFW_KEY_LEFT_SHIFT.toInt(), Align.END, Align.END, 42f, 133f, toggle = true, passThrough = true),
            b("attack", ControlKeys.MOUSE_LEFT, Align.END, Align.END, 133f, 95f, passThrough = true),
            b("use", ControlKeys.MOUSE_RIGHT, Align.END, Align.END, 42f, 57f, passThrough = true),
            b("inventory", K.GLFW_KEY_E.toInt(), Align.CENTER, Align.END, 2f, 0f, clearsHud = false).copy(hotbar = true),
            b("camera", K.GLFW_KEY_F5.toInt(), Align.CENTER, Align.START, -TOP_PITCH, 2f, TOP),
            b("chat", K.GLFW_KEY_T.toInt(), Align.CENTER, Align.START, 0f, 2f, TOP),
            b("pause", K.GLFW_KEY_ESCAPE.toInt(), Align.CENTER, Align.START, TOP_PITCH, 2f, TOP),
            b("keyboard", ControlKeys.KEYBOARD, Align.END, Align.START, 80f, 4f, MENU, inGame = false, inMenus = true, clearsHud = true),
            b("controls", ControlKeys.MENU, Align.CENTER, Align.START, 2 * TOP_PITCH, 2f, TOP),
            b("controls-menus", ControlKeys.MENU, Align.END, Align.START, 40f, 4f, MENU, inGame = false, inMenus = true, clearsHud = true),
            b("back", K.GLFW_KEY_ESCAPE.toInt(), Align.END, Align.START, 120f, 4f, MENU, inGame = false, inMenus = true, clearsHud = true),
            ControlButton("fps", emptyList(), ControlKind.OVERLAY, Align.START, Align.START, 12f, 12f, 136f, 100f, showInMenus = true),
            MENU_SHIFT,
        ),
    )
}

/**
 * Reads and writes the layout as JSON in the app's files. A missing or broken file reads as the default layout.
 * A file saved by a newer version of the app is never written over.
 */
class ControlLayoutStore(private val file: File) {
    fun load(): ControlLayout = runCatching { decode(file.readText()) }.getOrNull() ?: DefaultLayout.layout

    fun save(layout: ControlLayout) {
        val saved = savedVersion()
        if (saved != null && saved > ControlLayout.VERSION) {
            Log.w("PlControls", "Not saving over ${file.name}, saved by a newer version")
            return
        }
        runCatching {
            file.parentFile?.mkdirs()
            if (saved != null && saved < ControlLayout.VERSION) backUp(saved)
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(ControlLayout.serializer(), layout))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { Log.w("PlControls", "Could not save the controls layout", it) }
    }

    /**
     * Keeps a copy of a file saved by an older version, as `<name>.v<version>.bak`, before the first save in the
     * current format, since an older app can't read the new one.
     */
    private fun backUp(version: Int) {
        val backup = File(file.parentFile, "${file.nameWithoutExtension}.v$version.bak")
        if (!backup.exists()) file.copyTo(backup)
    }

    /** The version the file on disk says it was saved in; null when there is no readable file. */
    private fun savedVersion(): Int? = runCatching {
        json.parseToJsonElement(file.readText()).jsonObject["version"]?.jsonPrimitive?.intOrNull ?: 1
    }.getOrNull()

    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

        /** Whether [text] is one of our layouts saved by a newer version of the app, which this one can't read. */
        fun savedByNewer(text: String): Boolean = runCatching {
            val o = json.parseToJsonElement(text).jsonObject
            o["buttons"] is JsonArray && (o["version"]?.jsonPrimitive?.intOrNull ?: 1) > ControlLayout.VERSION
        }.getOrDefault(false)

        fun decode(text: String): ControlLayout? {
            val layout = json.decodeFromJsonElement(ControlLayout.serializer(), renameSprint(json.parseToJsonElement(text)))
            return layout.takeIf { it.version <= ControlLayout.VERSION && it.buttons.isNotEmpty() }?.migrated()?.normalized()
        }

        /**
         * Before version 3 a joystick's forwardLock meant edge sprint, which is gone, so the new forward lock starts off.
         */
        private fun renameSprint(root: JsonElement): JsonElement {
            val o = root as? JsonObject ?: return root
            if ((o["version"]?.jsonPrimitive?.intOrNull ?: 1) >= 3) return root
            val buttons = o["buttons"] as? JsonArray ?: return root
            val out = buttons.map { el ->
                val b = el as? JsonObject
                if (b == null || b["kind"]?.jsonPrimitive?.contentOrNull != ControlKind.JOYSTICK.name) el
                else JsonObject(b + ("forwardLock" to JsonPrimitive(false)))
            }
            return JsonObject(o + ("buttons" to JsonArray(out)))
        }

        fun inFiles(filesDir: File) = ControlLayoutLibrary.inFiles(filesDir).store(null)
    }
}

class NewerLayoutException : IllegalArgumentException("Saved by a newer version of the app")

/** A saved layout: [id] names its file and is what an instance stores; [name] is what the player sees. */
data class SavedLayout(val id: String, val name: String)

/**
 * The player's layouts: the default one in `layout.json` and saved ones in `layouts/<id>.json`, all under [dir].
 * The default layout has no id.
 */
class ControlLayoutLibrary(dir: () -> File) {
    constructor(dir: File) : this({ dir })

    /** Resolved on first use, so building the library touches no disk. */
    private val dir by lazy(dir)
    private val saved get() = File(dir, "layouts")

    fun list(): List<SavedLayout> =
        saved.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f ->
                val id = f.name.removeSuffix(".json")
                if (!validId(id)) return@mapNotNull null
                val layout = runCatching { ControlLayoutStore.decode(f.readText()) }.getOrNull() ?: return@mapNotNull null
                SavedLayout(id, layout.name.ifBlank { id })
            }
            .sortedBy { it.name.lowercase() }

    /** Whether layout [id] is saved and readable; a broken file counts as missing and is left alone. */
    fun exists(id: String): Boolean =
        validId(id) && File(saved, "$id.json").let { f -> f.isFile && runCatching { ControlLayoutStore.decode(f.readText()) }.getOrNull() != null }

    /** The store for layout [id], or for the default layout when [id] is null or no longer saved. */
    fun store(id: String?): ControlLayoutStore =
        if (id != null && exists(id)) ControlLayoutStore(File(saved, "$id.json")) else ControlLayoutStore(File(dir, "layout.json"))

    /** Saves [layout] as a new layout called [name] and returns it. */
    fun create(name: String, layout: ControlLayout): SavedLayout {
        var id: String
        do id = UUID.randomUUID().toString().take(8) while (File(saved, "$id.json").exists())
        ControlLayoutStore(File(saved, "$id.json")).save(layout.copy(name = name))
        return SavedLayout(id, name)
    }

    /**
     * Saves a layout file someone shared, ours or Pojav's and Amethyst's, as a new layout. Pojav places controls by
     * formulas, so they are worked out for a [w] × [h] px screen at [density]. The layout keeps its own name, else
     * takes [fileName] without its extension. Throws [NewerLayoutException] for one of ours this version can't
     * read, and something else when the text is neither.
     */
    fun import(text: String, fileName: String?, w: Float, h: Float, density: Float): Imported {
        if (ControlLayoutStore.savedByNewer(text)) throw NewerLayoutException()
        val ours = runCatching { ControlLayoutStore.decode(text) }.getOrNull()
        val result = ours?.let { PojavLayoutImport.Result(it, it.buttons.size, 0) } ?: PojavLayoutImport.read(text, w, h, density)
        val taken = list().map { it.name }.toSet()
        val base = result.layout.name.ifBlank { fileName?.let(LayoutShare::nameOf).orEmpty() }.ifBlank { "Layout" }.take(60)
        val name = if (base !in taken) base else generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { it !in taken }
        return Imported(create(name, result.layout.copy(hidden = false)), result.imported, result.skipped)
    }

    class Imported(val layout: SavedLayout, val imported: Int, val skipped: Int)

    /** The first of `[label] 2`, `[label] 3`, ... that no saved layout is called yet. */
    fun freeName(label: (Int) -> String): String {
        val taken = list().map { it.name }.toSet()
        return generateSequence(2) { it + 1 }.map(label).first { it !in taken }
    }

    companion object {
        /** Ids come from instance settings and name files, so only short plain ones count. */
        fun validId(id: String) = id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

        fun inFiles(filesDir: File) = ControlLayoutLibrary(File(filesDir, "controls"))

        fun inFiles(filesDir: () -> File) = ControlLayoutLibrary { File(filesDir(), "controls") }
    }
}
