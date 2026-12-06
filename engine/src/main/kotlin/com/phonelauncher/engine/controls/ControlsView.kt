package com.phonelauncher.engine.controls

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.SparseArray
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import androidx.core.view.WindowInsetsCompat
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the on-screen controls over the game and turns touch into game input. Every finger is routed on its own:
 * to the control under it, the hotbar, or the game itself ([TouchArea]). In edit mode, controls are moved by
 * dragging and resized by the handle on the selected one.
 */
@SuppressLint("ViewConstructor")
class ControlsView(context: Context, private val raw: InputSink) : View(context) {
    private val sink = HeldInput(raw)
    /** Called for the keyboard and controls menu buttons, with the button's bounds. */
    var onSpecial: (code: Int, bounds: RectF) -> Unit = { _, _ -> }
    var onSelection: (ControlButton?) -> Unit = {}
    /** A key that opens a text field in the game (chat, commands) was pressed. */
    var onTypingKey: () -> Unit = {}
    /** Mouse events that arrive as touch (clicks and drags). */
    var onMouse: (MotionEvent) -> Boolean = { false }

    var layout: ControlLayout = DefaultLayout.layout
        set(value) {
            // Hidden toggles and locked joysticks would stay latched with no button to let go of them.
            if (value.hidden && !field.hidden) {
                releaseToggles()
                unlock { true }
            }
            field = value.normalized()
            area.lookSpeed = field.lookSpeed
            refit()
            onLayoutSet()
            invalidate()
        }

    var settings = ControlSettings()
        set(value) {
            field = value
            area.longPressMs = value.longPressMs.toLong()
            area.mouseMode = value.mouseMode
            area.mouseSpeed = value.mouseSpeed
            refit()
            invalidate()
        }

    var editing = false
        set(value) {
            if (field == value) return
            releaseAll()
            field = value
            selectedId = null
            refit()
            invalidate()
        }

    var selectedId: String? = null
        private set(value) {
            field = value
            onSelection(selected)
        }
    val selected: ControlButton? get() = layout.buttons.firstOrNull { it.id == selectedId }

    /** Game window pixels per view pixel. */
    var windowScale = 1f
        set(value) { field = value; refit(); invalidate() }
    /** Minecraft's guiScale option, for finding the hotbar, the toasts and the scoreboard. */
    var guiScaleOption = 0
        set(value) { field = value; refit(); invalidate() }
    var grabbing = false
        private set
    /** Vertical shift in view pixels applied when the game surface slides above the soft keyboard. */
    var yOffset = 0f
        set(value) {
            val v = value.coerceAtLeast(0f)
            if (field == v) return
            field = v
            area.yOffset = v
            refit()
            invalidate()
        }
    /** The FPS overlay's measured size in px, used for its spot in the editor; null until it has been laid out. */
    var overlaySize: android.util.SizeF? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** Called whenever [layout] changes, so the FPS overlay can follow its spot. */
    var onLayoutSet: () -> Unit = {}
    /** Called when dragging or resizing a control in edit mode begins. */
    var onEditStart: () -> Unit = {}
    /** Called when dragging or resizing a control in edit mode finishes. */
    var onDragEnd: () -> Unit = {}
    /** Whether the FPS overlay is turned on; the editor only shows its spot then. */
    var overlayShown = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val colors = ControlColors.from(context)
    private val mcFont = minecraftTypeface(context)
    private val area = TouchArea(sink, slop = 10 * d, scrollStep = 16 * d)
    private val content = RectF()
    private val tmp = RectF()
    private val frame = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = mcFont }
    private val dash = DashPathEffect(floatArrayOf(6 * d, 5 * d), 0f)
    private val cursor = Path()

    private sealed interface Target
    private data class Press(val id: String) : Target
    private data class Stick(val id: String, val cx: Float, val cy: Float, val r: Float, val locks: Boolean) : Target
    private object Bar : Target
    private object Game : Target
    private object Second : Target
    private object Ignored : Target
    private data class Drag(val id: String, val dx: Float, val dy: Float) : Target
    private data class Resize(val id: String) : Target

    private val pointers = SparseArray<Target>()
    private val toggled = HashSet<String>()
    /** Toggles hidden in menus, let go of while a menu is open and held again when the game takes the mouse back. */
    private val paused = HashSet<String>()
    private val pressedIds = HashSet<String>()
    /** Fingers on pass-through controls: last x, last y, and 1 once they moved past the slop. */
    private val looks = SparseArray<FloatArray>()
    /** Fingers that went down on a swipeable button, so they press whichever swipeable button they are over. */
    private val swipes = android.util.SparseBooleanArray()
    private val slop = 10 * d
    private val sticks = HashMap<String, StickInput>()
    private var thumbX = 0f
    private var thumbY = 0f
    private var stickId: String? = null
    private var barSlot = -1
    private val longPress = Runnable { area.tick(SystemClock.uptimeMillis()) }
    private val dropHeld = Runnable {
        if (barSlot < 0) return@Runnable
        // Ctrl+Q drops the whole stack. Minecraft reads Ctrl when its next tick handles the Q, not when Q arrives,
        // so a held sprint stays let go of until a few frames later.
        val ctrl = ctrlHeld()
        if (ctrl) {
            raw.key(K.GLFW_KEY_LEFT_CONTROL.toInt(), false)
            ctrlReleased = true
        }
        sink.key(K.GLFW_KEY_Q.toInt(), true)
        sink.key(K.GLFW_KEY_Q.toInt(), false)
        if (ctrl) {
            removeCallbacks(restoreCtrl)
            postDelayed(restoreCtrl, DROP_CTRL_GAP_MS)
        }
    }
    private var ctrlReleased = false
    private val restoreCtrl = Runnable {
        if (!ctrlReleased) return@Runnable
        ctrlReleased = false
        if (ctrlHeld()) raw.key(K.GLFW_KEY_LEFT_CONTROL.toInt(), true)
    }
    /** The scale controls are drawn at; see [ControlLayout.fitScale]. Kept while editing so controls hold still. */
    private var fit = 1f

    init {
        BlockSkin.setTypeface(mcFont)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun setGrabbing(value: Boolean) {
        if (grabbing == value) return
        grabbing = value
        unlock { !allowedNow(it) }
        releaseHiddenPointers()
        if (area.active) {
            removeCallbacks(longPress)
            area.cancel()
        }
        syncTogglesForMode()
        invalidate()
    }

    /** True when [b] belongs to the current grabbing state (in-game vs menus). */
    private fun allowedNow(b: ControlButton): Boolean = if (grabbing) b.showInGame else b.showInMenus

    /** Releases active presses on controls hidden by a mode change so held inputs never stick. */
    private fun releaseHiddenPointers() {
        val drop = ArrayList<Int>()
        for (i in 0 until pointers.size()) {
            val pid = pointers.keyAt(i)
            val t = pointers.valueAt(i)
            if (t is Press) {
                val b = layout.buttons.firstOrNull { it.id == t.id }
                if (b == null || !allowedNow(b)) {
                    end(t, cancel = true)
                    drop += pid
                }
            }
        }
        for (pid in drop) {
            pointers.remove(pid)
            looks.remove(pid)
            swipes.delete(pid)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) releaseAll(keepToggles = true)
    }

    override fun onDetachedFromWindow() {
        releaseAll()
        super.onDetachedFromWindow()
    }

    /** Ends the forward lock of each locked joystick [which] picks; a finger held on one keeps it. */
    private fun unlock(which: (ControlButton) -> Boolean) {
        for ((id, input) in sticks) {
            if (!input.locked) continue
            val b = layout.buttons.firstOrNull { it.id == id }
            if (b == null || which(b)) input.clear()
        }
    }

    /** Lets go of every held key, button and toggle; for pausing, edit mode and focus loss. */
    fun releaseAll(keepToggles: Boolean = false) {
        removeCallbacks(restoreCtrl)
        ctrlReleased = false
        for (i in 0 until pointers.size()) end(pointers.valueAt(i), cancel = true)
        pointers.clear()
        looks.clear()
        swipes.clear()
        if (keepToggles) paused.addAll(toggled) else releaseToggles()
        pressedIds.clear()
        sticks.values.forEach { it.clear() }
        sink.releaseAll()
        invalidate()
    }

    /** Re-presses paused toggles that are allowed in the current grabbing/menu state. */
    fun resumeToggles() {
        val iter = paused.iterator()
        while (iter.hasNext()) {
            val id = iter.next()
            val b = layout.buttons.firstOrNull { it.id == id }
            if (b == null || id !in toggled || !b.toggle) {
                iter.remove()
            } else if (allowedNow(b)) {
                b.keys.forEach { ControlKeys.send(sink, it, true) }
                iter.remove()
            }
        }
    }

    private fun releaseToggles() {
        for (id in toggled - paused) layout.buttons.firstOrNull { it.id == id }?.let { b -> b.keys.forEach { ControlKeys.send(sink, it, false) } }
        toggled.clear()
        paused.clear()
    }

    /**
     * Pauses in-game toggles while a menu is open and restores them after.
     * Clears menu-only toggles (such as Shift) when returning to the world so they never stick hidden.
     */
    private fun syncTogglesForMode() {
        if (!grabbing) {
            for (id in toggled) {
                val b = layout.buttons.firstOrNull { it.id == id } ?: continue
                if (b.showInMenus || id in paused) continue
                paused += id
                b.keys.forEach { ControlKeys.send(sink, it, false) }
            }
            return
        }
        val clear = toggled.filter { id ->
            val b = layout.buttons.firstOrNull { it.id == id }
            b == null || !b.showInGame
        }
        for (id in clear) {
            val wasHeld = id !in paused
            toggled -= id
            paused -= id
            if (wasHeld) layout.buttons.firstOrNull { it.id == id }?.keys?.forEach { ControlKeys.send(sink, it, false) }
        }
        resumeToggles()
    }

    private fun ctrlHeld(): Boolean = layout.buttons.any { b ->
        (b.id in toggled && b.id !in paused || b.id in pressedIds) && b.keys.any { it == K.GLFW_KEY_LEFT_CONTROL.toInt() || it == K.GLFW_KEY_RIGHT_CONTROL.toInt() }
    }

    private fun refit() {
        area.gestures = settings.gestures || !layout.hasAttackAndUse
        if (editing || content.isEmpty) return
        val most = layout.fitScale(settings.buttonScale, content.width() / d, content.height() / d)
        fit = HudRoom.fit(most) { trial ->
            fit = trial
            clearOfHud(inGame = true) != null
        }
    }

    fun replace(button: ControlButton) {
        layout = layout.copy(buttons = layout.buttons.map { if (it.id == button.id) button else it })
    }

    fun add(button: ControlButton) {
        layout = layout.copy(buttons = layout.buttons + button)
        selectedId = button.id
    }

    fun removeSelected() {
        val id = selectedId ?: return
        layout = layout.copy(buttons = layout.buttons.filterNot { it.id == id })
        selectedId = null
    }

    fun select(id: String?) {
        selectedId = id
        invalidate()
    }

    /** The area controls are placed in: the view minus display cutouts. */
    fun contentBounds(): RectF = RectF(content)

    fun rectOf(b: ControlButton, out: RectF = RectF()): RectF {
        if (b.clearsHud) hudPlaced()[b.id]?.let { out.set(it[0], it[1], it[2], it[3]); return out }
        return placedRect(b, out)
    }

    private var placed: Map<String, FloatArray> = emptyMap()
    private var placedFor: ControlLayout? = null
    private var placedKey: List<Any> = emptyList()

    /** Where the controls that clear the HUD go now; worked out again only when something it depends on changes. */
    private fun hudPlaced(): Map<String, FloatArray> {
        val key = listOf(width, height, yOffset, fit, windowScale, guiScaleOption, grabbing, editing, content.left, content.top, content.right, content.bottom, overlaySize ?: 0, settings.clusterClearsScoreboard)
        if (placedFor === layout && key == placedKey) return placed
        placedFor = layout
        placedKey = key
        if (grabbing) {
            placed = clearOfHud(true) ?: emptyMap()
            crowdedOut = emptySet()
        } else {
            val menus = clearOfMenus()
            placed = menus.filterValues { it != null }.mapValues { it.value!! }
            crowdedOut = if (editing) emptySet() else menus.filterValues { it == null }.keys
        }
        return placed
    }

    /** Menu controls with no room beside Minecraft's top row, hidden while it shows a screen. */
    private var crowdedOut: Set<String> = emptySet()

    private fun clearOfMenus(): Map<String, FloatArray?> = HudRoom.forMenus(
        layout.buttons.filter { shownIn(it, inGame = false) },
        { b -> placedRect(b, RectF()).let { floatArrayOf(it.left, it.top, it.right, it.bottom) } },
        (width * windowScale).toInt(), (height * windowScale).toInt(), guiScaleOption, windowScale,
        floatArrayOf(content.left, content.top, content.right, content.bottom), 4 * d,
    )

    private fun clearOfHud(inGame: Boolean): Map<String, FloatArray>? = HudRoom.forControls(
        layout.buttons.filter { it.kind == ControlKind.OVERLAY || shownIn(it, inGame) },
        { b -> placedRect(b, RectF()).let { floatArrayOf(it.left, it.top, it.right, it.bottom) } },
        (width * windowScale).toInt(), (height * windowScale).toInt(), guiScaleOption, windowScale,
        floatArrayOf(content.left, content.top, content.right, content.bottom), 4 * d,
        DefaultLayout.CLUSTER, settings.clusterClearsScoreboard,
    )

    /** Where [b] sits by its own position, before moving clear of the HUD. */
    private fun placedRect(b: ControlButton, out: RectF): RectF {
        if (b.hotbar && hotbarRect(out)) {
            val w = (width * windowScale).toInt()
            val h = ((height + yOffset) * windowScale).toInt()
            val bar = floatArrayOf(out.left * windowScale, out.top * windowScale, out.right * windowScale, out.bottom * windowScale)
            val e = Hotbar.beside(bar, Hotbar.guiScale(guiScaleOption, w, h), b.x * d * windowScale)
            out.set(e[0] / windowScale, e[1] / windowScale, e[2] / windowScale, e[3] / windowScale)
            return out
        }
        val s = if (b.kind == ControlKind.OVERLAY) detached(b) else scaled(b)
        val l = content.left + s.left(content.width(), d)
        val t = content.top + s.top(content.height(), d)
        out.set(l, t, l + s.width * d, t + s.height * d)
        return out
    }

    /** Minecraft's hotbar in view pixels; false before the view has a size. */
    private fun hotbarRect(out: RectF): Boolean {
        val w = (width * windowScale).toInt()
        val h = ((height + yOffset) * windowScale).toInt()
        if (w <= 0 || h <= 0) return false
        val e = Hotbar.bounds(w, h, Hotbar.guiScale(guiScaleOption, w, h))
        out.set(e[0] / windowScale, e[1] / windowScale - yOffset, e[2] / windowScale, e[3] / windowScale - yOffset)
        return true
    }

    /**
     * A control as the editor moves it: taken off the hotbar where it is now drawn, and the FPS overlay's spot at
     * the overlay's real size.
     */
    private fun detached(b: ControlButton): ControlButton {
        if (b.kind == ControlKind.OVERLAY) return overlaySize?.let { b.copy(width = it.width / d, height = it.height / d) } ?: b
        if (!b.hotbar) return b
        val r = rectOf(b)
        val size = r.height() / d / fit
        return movedTo(b.copy(hotbar = false, width = size, height = size), r.left, r.top)
    }

    /** The control at the drawn scale: its size and its offset from the anchored edge both grow, so gaps do too. */
    private fun scaled(b: ControlButton) =
        if (fit == 1f || b.kind == ControlKind.OVERLAY) b else b.copy(x = b.x * fit, y = b.y * fit, width = b.width * fit, height = b.height * fit)

    private fun movedTo(b: ControlButton, left: Float, top: Float): ControlButton {
        val m = scaled(b).movedTo(left - content.left, top - content.top, content.width(), content.height(), d)
        val s = if (b.kind == ControlKind.OVERLAY) 1f else fit
        return m.copy(x = m.x / s, y = m.y / s, width = b.width, height = b.height)
    }

    private var lastInsets: WindowInsetsCompat? = null

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val compat = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
        lastInsets = compat
        updateContent(compat)
        return super.onApplyWindowInsets(insets)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updateContent(lastInsets)
    }

    private fun updateContent(insets: WindowInsetsCompat?) {
        val cut = insets?.getInsets(WindowInsetsCompat.Type.displayCutout())
        val l = (cut?.left ?: 0).toFloat()
        val t = (cut?.top ?: 0).toFloat()
        val r = (cut?.right ?: 0).toFloat()
        val b = (cut?.bottom ?: 0).toFloat()
        val changed = content.left != l || content.top != t || content.right != width - r || content.bottom != height - b
        content.set(l, t, width - r, height - b)
        area.setBounds(width.toFloat(), height.toFloat())
        refit()
        if (changed) onLayoutSet()
        invalidate()
    }

    /** Whether [b] shows in game or in menus, leaving the FPS overlay's spot aside. */
    private fun shownIn(b: ControlButton, inGame: Boolean): Boolean = when {
        !(if (inGame) b.showInGame else b.showInMenus) -> false
        !editing && layout.hidden -> b.keys.any { it == ControlKeys.MENU || it == ControlKeys.HIDE_CONTROLS || it == ControlKeys.VIRTUAL_MOUSE }
        else -> true
    }

    /** The editor shows the controls of the current mode, so in-game and menu buttons sharing a spot don't overlap. */
    internal fun visible(b: ControlButton): Boolean = when {
        b.kind == ControlKind.OVERLAY -> editing && overlayShown
        !grabbing && run { hudPlaced(); b.id in crowdedOut } -> false
        else -> shownIn(b, grabbing)
    }

    // Touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return onMouse(e)
        if (editing) {
            editTouch(e)
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val pid = e.getPointerId(i)
                // Clean up a stale slot if the system dropped an earlier up event so held inputs never leak.
                pointers.get(pid)?.let { stale ->
                    end(stale, cancel = true)
                    pointers.remove(pid)
                    looks.remove(pid)
                    swipes.delete(pid)
                }
                val t = hit(e.getX(i), e.getY(i)).let { if (it is Stick && held(it)) Ignored else it }
                pointers.put(pid, t)
                val b = (t as? Press)?.let { p -> layout.buttons.firstOrNull { it.id == p.id } }
                if (b?.passThrough == true) looks.put(pid, floatArrayOf(e.getX(i), e.getY(i), 0f))
                if (b != null && swipes(b)) swipes.put(pid, true)
                begin(t, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_MOVE -> {
                var gameIdx = -1
                var secondIdx = -1
                if (!grabbing) {
                    for (i in 0 until e.pointerCount) {
                        when (pointers.get(e.getPointerId(i))) {
                            Game -> gameIdx = i
                            Second -> secondIdx = i
                            else -> {}
                        }
                    }
                }
                val twoFingerScroll = gameIdx >= 0 && secondIdx >= 0
                if (twoFingerScroll) area.scrollMove(e.getY(gameIdx), e.getY(secondIdx))
                for (i in 0 until e.pointerCount) {
                    val pid = e.getPointerId(i)
                    if (swipes.get(pid)) swipe(pid, e.getX(i), e.getY(i))
                    val t = pointers.get(pid)
                    if (t != null && !(twoFingerScroll && (t == Game || t == Second))) move(t, e.getX(i), e.getY(i))
                    looks.get(pid)?.let { look(it, e.getX(i), e.getY(i)) }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                val id = e.getPointerId(idx)
                val target = pointers.get(id)
                if (target == Second) area.secondUp()
                target?.let { end(it, cancel = false, x = e.getX(idx), y = e.getY(idx)) }
                pointers.remove(id)
                looks.remove(id)
                swipes.delete(id)
                // On the final finger up, cancel any orphaned pointers left behind by a dropped pointer-up.
                if (e.actionMasked == MotionEvent.ACTION_UP && pointers.size() > 0) {
                    for (j in 0 until pointers.size()) end(pointers.valueAt(j), cancel = true)
                    pointers.clear()
                    pressedIds.clear()
                    looks.clear()
                    swipes.clear()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until pointers.size()) end(pointers.valueAt(i), cancel = true)
                pointers.clear()
                pressedIds.clear()
                looks.clear()
                swipes.clear()
            }
        }
        return true
    }

    private fun hit(x: Float, y: Float): Target {
        val shown = layout.buttons.asReversed().filter(::visible)
        // A control's own rectangle wins over a neighbour's grown touch area.
        val b = shown.firstOrNull { rectOf(it, tmp).contains(x, y) }
            ?: shown.filter { grown(it).contains(x, y) }.minByOrNull { rectOf(it, tmp).let { r -> hypot(r.centerX() - x, r.centerY() - y) } }
        if (b != null) {
            if (b.kind == ControlKind.JOYSTICK) {
                rectOf(b, tmp)
                return Stick(b.id, tmp.centerX(), tmp.centerY(), tmp.width() / 2f, b.forwardLock)
            }
            return Press(b.id)
        }
        if (grabbing && slotAt(x, y) != null) return Bar
        val blocked = when (settings.blockedHalf) {
            BlockedHalf.LEFT -> x < width / 2f
            BlockedHalf.RIGHT -> x >= width / 2f
            BlockedHalf.NONE -> false
        }
        if (blocked) return Ignored
        if (!area.active) return Game
        if (!grabbing && (0 until pointers.size()).none { pointers.valueAt(it) == Second }) return Second
        return Ignored
    }

    /** [b]'s touch area: its rectangle, grown to [MIN_TARGET] dp where it is smaller. */
    private fun grown(b: ControlButton): RectF {
        val r = rectOf(b, RectF())
        val growX = max(0f, (MIN_TARGET * d - r.width()) / 2f)
        val growY = max(0f, (MIN_TARGET * d - r.height()) / 2f)
        r.inset(-growX, -growY)
        return r
    }

    private fun swipes(b: ControlButton) = b.swipeable && !b.toggle && b.kind == ControlKind.BUTTON && b.keys.none { it in ControlKeys.specials }

    /** Moves a swiping finger's press to the swipeable button under it, or lets go between buttons. */
    private fun swipe(pointer: Int, x: Float, y: Float) {
        val now = (pointers.get(pointer) as? Press)?.id
        val under = (hit(x, y) as? Press)?.takeIf { p -> layout.buttons.firstOrNull { it.id == p.id }?.let(::swipes) == true }
        if (under?.id == now) return
        looks.remove(pointer)
        pointers.get(pointer)?.let(::end)
        pointers.put(pointer, under ?: Ignored)
        if (under != null) begin(under, x, y)
    }

    private fun begin(t: Target, x: Float, y: Float) {
        when (t) {
            is Press -> {
                val b = layout.buttons.firstOrNull { it.id == t.id } ?: return
                if (b.keys.all { it in ControlKeys.specials }) {
                    pressedIds += b.id
                } else if (b.toggle) {
                    val on = toggled.add(b.id)
                    if (on) {
                        paused.remove(b.id)
                        b.keys.forEach { ControlKeys.send(sink, it, true) }
                    } else {
                        toggled.remove(b.id)
                        val wasHeld = !paused.remove(b.id)
                        if (wasHeld) b.keys.forEach { ControlKeys.send(sink, it, false) }
                    }
                } else {
                    pressedIds += b.id
                    b.keys.forEach { ControlKeys.send(sink, it, true) }
                    if (b.keys.any { it == K.GLFW_KEY_T.toInt() || it == K.GLFW_KEY_SLASH.toInt() }) onTypingKey()
                }
            }
            is Stick -> {
                stickId = t.id
                pressedIds += t.id
                sticks.getOrPut(t.id) { StickInput(sink) }.down()
                stick(t, x, y)
            }
            Bar -> bar(x, y)
            Game -> {
                area.down(x, y, SystemClock.uptimeMillis())
                postDelayed(longPress, area.longPressMs)
            }
            Second -> area.secondDown(y)
            else -> {}
        }
        invalidate()
    }

    /** A finger held on a pass-through control turns the camera once it moves past the slop. */
    private fun look(l: FloatArray, x: Float, y: Float) {
        if (!grabbing) return
        if (l[2] == 0f) {
            if (hypot(x - l[0], y - l[1]) <= slop) return
            l[2] = 1f
        } else {
            sink.cursorBy((x - l[0]) * layout.lookSpeed, (y - l[1]) * layout.lookSpeed)
        }
        l[0] = x
        l[1] = y
    }

    private fun moved() {
        if (settings.mouseMode && !grabbing) invalidate()
    }

    private fun move(t: Target, x: Float, y: Float) {
        when (t) {
            is Stick -> stick(t, x, y)
            Bar -> bar(x, y)
            Game -> area.move(x, y, SystemClock.uptimeMillis()).also { moved() }
            Second -> area.secondMove(y)
            else -> {}
        }
    }

    private fun held(s: Stick) = (0 until pointers.size()).any { (pointers.valueAt(it) as? Stick)?.id == s.id }

    /** How many fingers are on [t]; one that is lifting still counts until it is removed. */
    private fun fingersOn(t: Target) = (0 until pointers.size()).count { pointers.valueAt(it) == t }

    /** [cancel] lets go without acting: a finger on the game that has not moved is not a tap. */
    private fun end(t: Target, cancel: Boolean = false, x: Float = Float.NaN, y: Float = Float.NaN) {
        when (t) {
            is Press -> {
                val b = layout.buttons.firstOrNull { it.id == t.id }
                if (b != null) {
                    if (!cancel && !x.isNaN() && grown(b).contains(x, y)) {
                        b.keys.filter { it in ControlKeys.specials }.forEach { onSpecial(it, rectOf(b)) }
                    }
                    if (!b.toggle) b.keys.filterNot { it in ControlKeys.specials }.forEach { ControlKeys.send(sink, it, false) }
                }
                if (fingersOn(t) <= 1) pressedIds -= t.id
            }
            is Stick -> {
                sticks[t.id]?.up(cancel)
                stickId = null
                pressedIds -= t.id
                thumbX = 0f; thumbY = 0f
            }
            Bar -> {
                barSlot = -1
                removeCallbacks(dropHeld)
            }
            Game -> {
                removeCallbacks(longPress)
                if (cancel) area.cancel() else area.up(SystemClock.uptimeMillis())
            }
            else -> {}
        }
        invalidate()
    }

    private fun stick(s: Stick, x: Float, y: Float) {
        val dx = x - s.cx
        val dy = y - s.cy
        val dist = hypot(dx, dy)
        val maxThumb = s.r / 2f
        val k = if (dist > maxThumb && dist > 0f) maxThumb / dist else 1f
        thumbX = dx * k
        thumbY = dy * k
        sticks.getOrPut(s.id) { StickInput(sink) }.move(dx / s.r, dy / s.r, s.locks)
        invalidate()
    }

    private fun slotAt(x: Float, y: Float): Int? {
        val w = (width * windowScale).toInt()
        val h = ((height + yOffset) * windowScale).toInt()
        if (w <= 0 || h <= 0) return null
        return Hotbar.slotAt(x * windowScale, (y + yOffset) * windowScale, w, h, Hotbar.guiScale(guiScaleOption, w, h))
    }

    /** Picks the slot under the finger; holding it there drops one of its items, as on Bedrock. */
    private fun bar(x: Float, y: Float) {
        val slot = slotAt(x, y) ?: run {
            barSlot = -1
            removeCallbacks(dropHeld)
            return
        }
        if (slot == barSlot) return
        barSlot = slot
        val key = K.GLFW_KEY_1 + slot
        sink.key(key, true)
        sink.key(key, false)
        removeCallbacks(dropHeld)
        postDelayed(dropHeld, settings.longPressMs.toLong() * 2)
    }

    // Editing

    private fun editTouch(e: MotionEvent) {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val sel = selected
                val t: Target = if (sel != null && sel.kind != ControlKind.OVERLAY && handleRect(rectOf(sel)).contains(x, y)) {
                    Resize(sel.id)
                } else {
                    val shown = layout.buttons.asReversed().filter(::visible)
                    val b = shown.firstOrNull { rectOf(it, tmp).contains(x, y) }
                        ?: shown.filter { grown(it).contains(x, y) }.minByOrNull { rectOf(it, tmp).let { r -> hypot(r.centerX() - x, r.centerY() - y) } }
                    selectedId = b?.id
                    if (b == null) Ignored else rectOf(b, tmp).let { Drag(b.id, x - it.left, y - it.top) }
                }
                pointers.put(e.getPointerId(0), t)
                if (t is Drag || t is Resize) onEditStart()
            }
            MotionEvent.ACTION_MOVE -> when (val t = pointers.get(e.getPointerId(0))) {
                is Drag -> layout.buttons.firstOrNull { it.id == t.id }?.let(::detached)?.let { b ->
                    val w = scaled(b).width * d
                    val h = scaled(b).height * d
                    val l = snap(x - t.dx).coerceIn(content.left, max(content.left, content.right - w))
                    val top = snap(y - t.dy).coerceIn(content.top, max(content.top, content.bottom - h))
                    replace(movedTo(b, l, top).copy(clearsHud = false))
                }
                is Resize -> layout.buttons.firstOrNull { it.id == t.id }?.let(::detached)?.let { b ->
                    val r = rectOf(b)
                    var nw = ((x - r.left) / d / fit).coerceIn(MIN_SIZE, MAX_SIZE)
                    var nh = ((y - r.top) / d / fit).coerceIn(MIN_SIZE, MAX_SIZE)
                    if (b.kind == ControlKind.JOYSTICK || abs(b.width - b.height) < 0.5f) { nw = max(nw, nh); nh = nw }
                    nw = nw.roundToInt().toFloat(); nh = nh.roundToInt().toFloat()
                    replace(movedTo(b.copy(width = nw, height = nh), r.left, r.top).copy(clearsHud = false))
                }
                else -> {}
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasEdit = pointers.size() > 0 && (pointers.valueAt(0) is Drag || pointers.valueAt(0) is Resize)
                pointers.clear()
                if (wasEdit) onDragEnd()
            }
        }
        invalidate()
    }

    private fun snap(v: Float): Float = (v / (4 * d)).roundToInt() * 4 * d

    private fun handleRect(r: RectF): RectF {
        val s = HANDLE * d
        return RectF(r.right - s, r.bottom - s, r.right + s, r.bottom + s)
    }

    // Drawing

    override fun onDraw(canvas: Canvas) {
        if (editing) canvas.drawColor(withAlpha(colors.surface, 0.45f))
        for (b in layout.buttons) {
            if (!visible(b)) continue
            rectOf(b, tmp)
            val alpha = if (editing) max(b.opacity, 0.6f) else b.opacity
            if (b.kind == ControlKind.OVERLAY) {
                fill.color = withAlpha(colors.surfaceHigh, 0.7f)
                canvas.drawRoundRect(tmp, 12 * d, 12 * d, fill)
                label.color = colors.onSurface
                label.textSize = 14 * d
                canvas.drawText("FPS", tmp.centerX(), tmp.centerY() - (label.descent() + label.ascent()) / 2f, label)
            } else if (b.kind == ControlKind.JOYSTICK) {
                val active = b.id == stickId
                val input = sticks[b.id]
                val locked = !active && input?.locked == true
                val kx = tmp.centerX() + if (active) thumbX else 0f
                val ky = if (locked) tmp.top + tmp.width() / 4f else tmp.centerY() + if (active) thumbY else 0f
                val lockIcon = input != null && (input.armed || locked)
                BlockSkin.drawStick(canvas, tmp, kx, ky, b.id in pressedIds, alpha, lockIcon)
            } else {
                // Escape pauses the game in the world and goes back in menus.
                val icon = if (b.label == null) ControlKeys.icon(b.keys)?.let { if (it == ControlKeys.Icon.PAUSE && !grabbing) ControlKeys.Icon.CLOSE else it } else null
                val label = b.label ?: if (icon == null) ControlKeys.shortLabel(b.keys) else null
                BlockSkin.drawButton(canvas, tmp, icon, label, b.id in pressedIds || b.id in toggled, alpha, b.color, b.shape)
            }
            if (editing) drawEditFrame(canvas, b, tmp)
        }
        if (!editing && !grabbing && settings.mouseMode) drawCursor(canvas, area.cursorX, area.cursorY)
    }

    /** An arrow pointer for mouse mode; the game hides its own cursor on touch screens. */
    private fun drawCursor(canvas: Canvas, x: Float, y: Float) {
        val s = 18 * d * settings.cursorSize
        cursor.reset()
        cursor.moveTo(x, y)
        cursor.lineTo(x, y + s)
        cursor.lineTo(x + s * 0.28f, y + s * 0.74f)
        cursor.lineTo(x + s * 0.68f, y + s * 0.7f)
        cursor.close()
        fill.color = colors.onSurface
        canvas.drawPath(cursor, fill)
        stroke.pathEffect = null
        stroke.strokeWidth = 1.5f * d
        stroke.color = colors.surface
        canvas.drawPath(cursor, stroke)
    }

    private fun drawEditFrame(canvas: Canvas, b: ControlButton, r: RectF) {
        val sel = b.id == selectedId
        stroke.strokeWidth = (if (sel) 2.5f else 1.5f) * d
        stroke.pathEffect = if (sel) null else dash
        stroke.color = if (sel) colors.primary else withAlpha(colors.onSurface, 0.7f)
        val radius = min(r.width(), r.height()) / 2f
        frame.set(r)
        frame.inset(-3 * d, -3 * d)
        canvas.drawRoundRect(frame, radius + 3 * d, radius + 3 * d, stroke)
        stroke.pathEffect = null
        if (sel && b.kind != ControlKind.OVERLAY) {
            fill.color = colors.primary
            canvas.drawCircle(r.right, r.bottom, 9 * d, fill)
            fill.color = colors.onPrimary
            canvas.drawCircle(r.right, r.bottom, 3.5f * d, fill)
        }
    }

    companion object {
        private const val MIN_TARGET = 48f
        private const val HANDLE = 24f
        const val MIN_SIZE = 24f
        const val MAX_SIZE = 240f
        /** Long enough for a few frames even when the game runs slowly. */
        const val DROP_CTRL_GAP_MS = 500L
    }
}

/** Which movement keys a joystick sends for a thumb at ([nx], [ny]), in joystick radii from the center. */
object Joystick {
    private const val DEAD = 0.3f

    fun keys(nx: Float, ny: Float): Set<Int> = buildSet {
        if (hypot(nx, ny) < DEAD) return@buildSet
        val len = hypot(nx, ny)
        val ux = nx / len
        val uy = ny / len
        if (uy < -0.38f) add(K.GLFW_KEY_W.toInt())
        if (uy > 0.38f) add(K.GLFW_KEY_S.toInt())
        if (ux < -0.38f) add(K.GLFW_KEY_A.toInt())
        if (ux > 0.38f) add(K.GLFW_KEY_D.toInt())
    }

    /** The finger is pushed forward past the joystick's edge. */
    fun pastEdge(nx: Float, ny: Float): Boolean = ny < -1.1f && abs(nx) < -ny * 0.6f
}
