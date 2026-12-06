package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K

/**
 * What a control can send: a GLFW key code (zero or more), or one of the negative codes below. The negative codes
 * are PojavLauncher's, so imported layouts keep their meaning.
 */
object ControlKeys {
    const val NONE = 0
    const val KEYBOARD = -1
    /** Hides every control but the controls menu and these two toggles, like Pojav's "GUI" button. */
    const val HIDE_CONTROLS = -2
    const val MOUSE_LEFT = -3
    const val MOUSE_RIGHT = -4
    const val MOUSE_MIDDLE = -6
    const val SCROLL_UP = -7
    const val SCROLL_DOWN = -8
    /** Turns the menus' touchpad pointer (mouse mode) on or off. */
    const val VIRTUAL_MOUSE = -5
    const val MENU = -9
    const val MOUSE_BACK = -10
    const val MOUSE_FORWARD = -11

    const val GLFW_MOUSE_LEFT = 0
    const val GLFW_MOUSE_RIGHT = 1
    const val GLFW_MOUSE_MIDDLE = 2

    enum class Icon { JUMP, SNEAK, SPRINT, INVENTORY, CHAT, PAUSE, DROP, CAMERA, KEYBOARD, MENU, ATTACK, USE, HIDE, POINTER, CLOSE }

    /** Codes the overlay handles itself instead of sending to the game. */
    val specials = setOf(KEYBOARD, HIDE_CONTROLS, VIRTUAL_MOUSE, MENU)

    /** A key the editor offers. [action] is the Minecraft binding it triggers by default, shown next to [name]. */
    data class Choice(val code: Int, val name: String, val action: Action? = null)

    enum class Action(val icon: Icon?) {
        JUMP(Icon.JUMP), SNEAK(Icon.SNEAK), SPRINT(Icon.SPRINT), INVENTORY(Icon.INVENTORY), CHAT(Icon.CHAT),
        PAUSE(Icon.PAUSE), DROP(Icon.DROP), CAMERA(Icon.CAMERA), KEYBOARD(Icon.KEYBOARD), CONTROLS(Icon.MENU),
        ATTACK(Icon.ATTACK), USE(Icon.USE), PICK_BLOCK(null), SWAP_HANDS(null), PLAYER_LIST(null), COMMAND(null),
        SCREENSHOT(null), HIDE_HUD(null), DEBUG(null), ADVANCEMENTS(null), SCROLL_UP(null), SCROLL_DOWN(null),
        HIDE_CONTROLS(Icon.HIDE), VIRTUAL_MOUSE(Icon.POINTER), MOUSE_BACK(null), MOUSE_FORWARD(null),
    }

    val choices: List<Choice> = buildList {
        add(Choice(K.GLFW_KEY_SPACE.toInt(), "Space", Action.JUMP))
        add(Choice(K.GLFW_KEY_LEFT_SHIFT.toInt(), "Left Shift", Action.SNEAK))
        add(Choice(K.GLFW_KEY_LEFT_CONTROL.toInt(), "Left Ctrl", Action.SPRINT))
        add(Choice(K.GLFW_KEY_E.toInt(), "E", Action.INVENTORY))
        add(Choice(K.GLFW_KEY_Q.toInt(), "Q", Action.DROP))
        add(Choice(K.GLFW_KEY_T.toInt(), "T", Action.CHAT))
        add(Choice(K.GLFW_KEY_SLASH.toInt(), "/", Action.COMMAND))
        add(Choice(K.GLFW_KEY_ESCAPE.toInt(), "Esc", Action.PAUSE))
        add(Choice(K.GLFW_KEY_F5.toInt(), "F5", Action.CAMERA))
        add(Choice(K.GLFW_KEY_F.toInt(), "F", Action.SWAP_HANDS))
        add(Choice(K.GLFW_KEY_TAB.toInt(), "Tab", Action.PLAYER_LIST))
        add(Choice(K.GLFW_KEY_L.toInt(), "L", Action.ADVANCEMENTS))
        add(Choice(K.GLFW_KEY_F1.toInt(), "F1", Action.HIDE_HUD))
        add(Choice(K.GLFW_KEY_F2.toInt(), "F2", Action.SCREENSHOT))
        add(Choice(K.GLFW_KEY_F3.toInt(), "F3", Action.DEBUG))
        add(Choice(MOUSE_LEFT, "Left click", Action.ATTACK))
        add(Choice(MOUSE_RIGHT, "Right click", Action.USE))
        add(Choice(MOUSE_MIDDLE, "Middle click", Action.PICK_BLOCK))
        add(Choice(SCROLL_UP, "Scroll up", Action.SCROLL_UP))
        add(Choice(SCROLL_DOWN, "Scroll down", Action.SCROLL_DOWN))
        add(Choice(MOUSE_BACK, "Mouse 4", Action.MOUSE_BACK))
        add(Choice(MOUSE_FORWARD, "Mouse 5", Action.MOUSE_FORWARD))
        add(Choice(KEYBOARD, "Keyboard", Action.KEYBOARD))
        add(Choice(HIDE_CONTROLS, "Hide controls", Action.HIDE_CONTROLS))
        add(Choice(VIRTUAL_MOUSE, "Virtual mouse", Action.VIRTUAL_MOUSE))
        add(Choice(MENU, "Controls menu", Action.CONTROLS))
        val named = listOf(
            K.GLFW_KEY_ENTER to "Enter", K.GLFW_KEY_BACKSPACE to "Backspace", K.GLFW_KEY_LEFT_ALT to "Left Alt",
            K.GLFW_KEY_RIGHT_SHIFT to "Right Shift", K.GLFW_KEY_RIGHT_CONTROL to "Right Ctrl", K.GLFW_KEY_RIGHT_ALT to "Right Alt",
            K.GLFW_KEY_LEFT_SUPER to "Left Super", K.GLFW_KEY_RIGHT_SUPER to "Right Super", K.GLFW_KEY_MENU to "Menu key",
            K.GLFW_KEY_UP to "Up", K.GLFW_KEY_DOWN to "Down", K.GLFW_KEY_LEFT to "Left", K.GLFW_KEY_RIGHT to "Right",
            K.GLFW_KEY_INSERT to "Insert", K.GLFW_KEY_DELETE to "Delete", K.GLFW_KEY_HOME to "Home", K.GLFW_KEY_END to "End",
            K.GLFW_KEY_PAGE_UP to "Page Up", K.GLFW_KEY_PAGE_DOWN to "Page Down", K.GLFW_KEY_CAPS_LOCK to "Caps Lock",
            K.GLFW_KEY_SCROLL_LOCK to "Scroll Lock", K.GLFW_KEY_NUM_LOCK to "Num Lock", K.GLFW_KEY_PRINT_SCREEN to "Print Screen",
            K.GLFW_KEY_PAUSE to "Pause key", K.GLFW_KEY_APOSTROPHE to "'", K.GLFW_KEY_COMMA to ",", K.GLFW_KEY_MINUS to "-",
            K.GLFW_KEY_PERIOD to ".", K.GLFW_KEY_SEMICOLON to ";", K.GLFW_KEY_EQUAL to "=", K.GLFW_KEY_LEFT_BRACKET to "[",
            K.GLFW_KEY_BACKSLASH to "\\", K.GLFW_KEY_RIGHT_BRACKET to "]", K.GLFW_KEY_GRAVE_ACCENT to "`",
            K.GLFW_KEY_KP_DECIMAL to "Keypad .", K.GLFW_KEY_KP_DIVIDE to "Keypad /", K.GLFW_KEY_KP_MULTIPLY to "Keypad *",
            K.GLFW_KEY_KP_SUBTRACT to "Keypad -", K.GLFW_KEY_KP_ADD to "Keypad +", K.GLFW_KEY_KP_ENTER to "Keypad Enter",
            K.GLFW_KEY_KP_EQUAL to "Keypad =",
        )
        for ((code, name) in named) add(Choice(code.toInt(), name))
        for (c in 'A'..'Z') if (none { it.code == K.GLFW_KEY_A + (c - 'A') }) add(Choice(K.GLFW_KEY_A + (c - 'A'), c.toString()))
        for (d in 0..9) add(Choice(K.GLFW_KEY_0 + d, d.toString()))
        for (d in 0..9) add(Choice(K.GLFW_KEY_KP_0 + d, "Keypad $d"))
        for (f in 4..25) if (f != 5) add(Choice(K.GLFW_KEY_F1 + f - 1, "F$f"))
    }

    private val byCode = choices.associateBy { it.code }

    fun choice(code: Int): Choice? = byCode[code]

    fun name(code: Int): String = byCode[code]?.name ?: "Key $code"

    /** The icon for a control sending [codes], when its first key has one. */
    fun icon(codes: List<Int>): Icon? = codes.firstOrNull { it != NONE }?.let { byCode[it]?.action?.icon }

    /** Swaps scroll up and down, for data saved when scroll up moved the hotbar back a slot. */
    fun flipScroll(code: Int): Int = when (code) {
        SCROLL_UP -> SCROLL_DOWN
        SCROLL_DOWN -> SCROLL_UP
        else -> code
    }

    /** Short text for a control without an icon. */
    fun shortLabel(codes: List<Int>): String = codes.filter { it != NONE }.joinToString("+") {
        when (it) {
            MOUSE_LEFT -> "LMB"
            MOUSE_RIGHT -> "RMB"
            MOUSE_MIDDLE -> "MMB"
            SCROLL_UP -> "▲"
            SCROLL_DOWN -> "▼"
            MOUSE_BACK -> "M4"
            MOUSE_FORWARD -> "M5"
            K.GLFW_KEY_LEFT_SHIFT.toInt() -> "Shift"
            K.GLFW_KEY_LEFT_CONTROL.toInt() -> "Ctrl"
            K.GLFW_KEY_LEFT_ALT.toInt() -> "Alt"
            K.GLFW_KEY_BACKSPACE.toInt() -> "⌫"
            else -> name(it)
        }
    }

    /**
     * Sends one code's press or release to [sink]. The keyboard and the controls menu are not game input and are
     * left to the caller; returns false for them.
     */
    fun send(sink: InputSink, code: Int, down: Boolean): Boolean {
        when {
            code > 0 -> sink.key(code, down)
            code == MOUSE_LEFT -> sink.mouse(GLFW_MOUSE_LEFT, down)
            code == MOUSE_RIGHT -> sink.mouse(GLFW_MOUSE_RIGHT, down)
            code == MOUSE_MIDDLE -> sink.mouse(GLFW_MOUSE_MIDDLE, down)
            code == MOUSE_BACK -> sink.mouse(3, down)
            code == MOUSE_FORWARD -> sink.mouse(4, down)
            // As in Pojav: on release, and "up" is -1, which moves the hotbar to the next slot.
            code == SCROLL_UP -> if (!down) sink.scroll(-1f)
            code == SCROLL_DOWN -> if (!down) sink.scroll(1f)
            else -> return false
        }
        return true
    }
}
