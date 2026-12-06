package com.phonelauncher.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LocalReduceMotion

private val RingGap = 2.dp
private val RingWidth = 3.dp
private val RingSettle = 4.dp
private val FallbackCorner = 16.dp

/** The focused control of one window, and where it is inside the window's [FocusRingHost]. */
@Stable
internal class FocusRingState {
    var bounds by mutableStateOf<Rect?>(null)
        private set
    var shape by mutableStateOf<Shape?>(null)
        private set
    var node by mutableStateOf<FocusRingNode?>(null)
        private set
    var host: LayoutCoordinates? = null

    fun focus(n: FocusRingNode) {
        node = n
        update()
    }

    fun blur(n: FocusRingNode) {
        if (node !== n) return
        node = null
        bounds = null
        shape = null
    }

    fun update() {
        val n = node ?: return
        val h = host?.takeIf { it.isAttached }
        val c = n.layoutCoordinates()
        if (h == null || c == null) {
            bounds = null
            return
        }
        bounds = Rect(h.localPositionOf(c, n.inner.topLeft), n.inner.size)
        shape = n.shape
    }
}

internal val LocalFocusRing = staticCompositionLocalOf<FocusRingState?> { null }

/** Set over a top bar's back button and actions, so a page opened with a controller starts in its content. */
internal val LocalFocusInBar = staticCompositionLocalOf { false }

/**
 * Draws the focus ring of one window: a ring around whichever brick has focus, following that brick's shape, shown
 * only while a controller or keyboard drives the app. Touch never shows it. A touch outside the focused text field
 * lets go of it, which hides the keyboard.
 */
@Composable
fun FocusRingHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { FocusRingState() }
    val keyboard = GamepadKeys.navActive && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val motion = MaterialTheme.motionScheme
    val reduce = LocalReduceMotion.current
    val alpha by animateFloatAsState(if (keyboard && state.bounds != null) 1f else 0f, motion.fastEffectsSpec(), label = "focusRing")
    val settle = remember { Animatable(0f) }
    val target = state.node
    LaunchedEffect(target) {
        if (target == null || reduce) return@LaunchedEffect settle.snapTo(0f)
        settle.snapTo(1f)
        settle.animateTo(0f, motion.fastSpatialSpec())
    }
    val color = LauncherColors.accentText
    CompositionLocalProvider(LocalFocusRing provides state) {
        Box(
            modifier
                .onGloballyPositioned {
                    state.host = it
                    state.update()
                }
                .releaseFieldOnTouch { state.host }
                .drawWithContent {
                    drawContent()
                    val b = state.bounds ?: return@drawWithContent
                    if (alpha > 0f) drawRing(b, state.shape, color.copy(alpha = alpha), settle.value)
                },
            propagateMinConstraints = true,
        ) { content() }
    }
}

/**
 * The ring is the control's own outline stroked wide, with the control and a thin gap cut back out, so it stays
 * concentric with any shape: pills, cookies, a row's mixed corners.
 */
internal fun DrawScope.drawRing(bounds: Rect, shape: Shape?, color: Color, settle: Float) {
    if (bounds.width <= 0f || bounds.height <= 0f) return
    val gap = (RingGap + RingSettle * settle).toPx()
    val width = RingWidth.toPx()
    val outlineShape = shape ?: RoundedCornerShape(minOf(FallbackCorner.toPx(), bounds.height / 2f))
    val outline = outlineShape.createOutline(bounds.size, layoutDirection, this)
    val pad = gap + width
    val layer = Rect(bounds.left - pad, bounds.top - pad, bounds.right + pad, bounds.bottom + pad)
    drawIntoCanvas { canvas ->
        canvas.saveLayer(layer, Paint())
        translate(bounds.left, bounds.top) {
            drawOutline(outline, color, style = Stroke(width = pad * 2))
            drawOutline(outline, Color.Black, style = Stroke(width = gap * 2), blendMode = BlendMode.Clear)
            drawOutline(outline, Color.Black, blendMode = BlendMode.Clear)
        }
        canvas.restore()
    }
}

/**
 * Gives the focus ring this control's [shape], and lets a page find the control again when it opens. Bricks put it
 * on the modifier they hand to the Material component, so it sees that component's own focus.
 */
fun Modifier.focusRing(shape: Shape): Modifier = this then FocusRingElement(shape, 0.dp)

/**
 * For a Material control smaller than the touch target, which pads itself out to it: the ring's node does that padding
 * instead, so it knows where the visible control sits and the ring hugs it rather than the padded box.
 */
@Composable
internal fun RingedControl(shape: Shape, modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    val touch = LocalMinimumInteractiveComponentSize.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        content(modifier.then(FocusRingElement(shape, touch)))
    }
}

private class FocusRingElement(private val shape: Shape, private val touch: Dp) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape, touch)
    override fun update(node: FocusRingNode) = node.update(shape, touch)
    override fun equals(other: Any?) = other is FocusRingElement && other.shape == shape && other.touch == touch
    override fun hashCode() = shape.hashCode() * 31 + touch.hashCode()
    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
        properties["shape"] = shape
        properties["touch"] = touch
    }
}

internal class FocusRingNode(shape: Shape, private var touch: Dp) :
    Modifier.Node(),
    LayoutModifierNode,
    FocusEventModifierNode,
    FocusRequesterModifierNode,
    GlobalPositionAwareModifierNode,
    ObserverModifierNode,
    CompositionLocalConsumerModifierNode {
    var shape: Shape = shape
        private set
    var focused = false
        private set
    var inBar = false
        private set

    /** The visible control inside this node's box, which is bigger only when it pads out to the touch target. */
    var inner = Rect.Zero
        private set
    private var ring: FocusRingState? = null
    private var screen: FocusScreenState? = null

    fun update(shape: Shape, touch: Dp) {
        this.shape = shape
        if (touch != this.touch) {
            this.touch = touch
            invalidateMeasurement()
        }
        if (focused) ring?.update()
    }

    fun layoutCoordinates(): LayoutCoordinates? = if (isAttached) requireLayoutCoordinates().takeIf { it.isAttached } else null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val min = if (touch.isSpecified && touch > 0.dp) touch.roundToPx() else 0
        val width = maxOf(placeable.width, min)
        val height = maxOf(placeable.height, min)
        val x = (width - placeable.width) / 2
        val y = (height - placeable.height) / 2
        inner = Rect(x.toFloat(), y.toFloat(), (x + placeable.width).toFloat(), (y + placeable.height).toFloat())
        return layout(width, height) { placeable.place(x, y) }
    }

    override fun onAttach() = readLocals()

    override fun onObservedReadsChanged() = readLocals()

    private fun readLocals() = observeReads {
        val newRing = currentValueOf(LocalFocusRing)
        if (newRing !== ring && focused) {
            ring?.blur(this)
            newRing?.focus(this)
        }
        ring = newRing
        inBar = currentValueOf(LocalFocusInBar)
        val newScreen = currentValueOf(LocalFocusScreen)
        if (newScreen !== screen) {
            screen?.nodes?.remove(this)
            screen = newScreen?.also { it.nodes += this }
        }
    }

    override fun onDetach() {
        if (focused) ring?.blur(this)
        focused = false
        screen?.nodes?.remove(this)
        screen = null
        ring = null
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused) {
            focused = true
            ring?.focus(this)
            screen?.focused(this)
        } else if (focused) {
            focused = false
            ring?.blur(this)
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (focused) ring?.update()
    }
}

/** The controls of one page, so the page can put focus on one when a controller opens it or comes back to it. */
internal class FocusScreenState {
    val nodes = LinkedHashSet<FocusRingNode>()
    var coordinates: LayoutCoordinates? = null
    var hasFocus = false
    var active = false
    var picked = false
    var onSave: (FloatArray) -> Unit = {}

    var last: FocusRingNode? = null

    fun focused(node: FocusRingNode) {
        last = node
        if (!active || !picked) return
        node.layoutCoordinates()?.let(::rectOf)?.let(onSave)
    }

    /** [c]'s bounds relative to the page, as left, top, right, bottom. */
    fun rectOf(c: LayoutCoordinates): FloatArray? {
        val page = coordinates?.takeIf { it.isAttached } ?: return null
        if (!c.isAttached) return null
        val origin = page.positionInWindow()
        val b = c.boundsInWindow().translate(-origin)
        return floatArrayOf(b.left, b.top, b.right, b.bottom)
    }

    private fun visible(): List<Pair<FocusRingNode, Rect>> {
        val page = coordinates?.takeIf { it.isAttached } ?: return emptyList()
        val size = page.size
        return nodes.mapNotNull { node ->
            val r = node.layoutCoordinates()?.let(::rectOf) ?: return@mapNotNull null
            val rect = Rect(r[0], r[1], r[2], r[3])
            if (rect.isEmpty || rect.right <= 0f || rect.bottom <= 0f || rect.left >= size.width || rect.top >= size.height) null else node to rect
        }
    }

    /** The control at the top of the page's content: rows, cards and buttons before round icon buttons, which mostly sit in bars. */
    fun first(): FocusRingNode? = visible()
        .sortedWith(compareBy({ it.first.inBar }, { it.first.shape == CircleShape }, { it.second.top }, { it.second.left }))
        .firstOrNull()?.first

    /** The control nearest to where focus was, after coming back to the page. */
    fun nearest(saved: FloatArray): FocusRingNode? {
        val center = Offset((saved[0] + saved[2]) / 2f, (saved[1] + saved[3]) / 2f)
        return visible().minByOrNull { (it.second.center - center).getDistanceSquared() }?.first
    }
}

internal val LocalFocusScreen = staticCompositionLocalOf<FocusScreenState?> { null }

/** False inside a [FocusScreen] that is animating away, so its Start action and L1 and R1 tabs stop listening. */
internal val LocalFocusScreenActive = compositionLocalOf { true }

/**
 * A page with another drawn over it. While [covered], controller and keyboard focus can't move into it, focus already in it
 * is let go, and its Start action and L1 and R1 tabs stop listening.
 */
@Composable
fun CoveredPage(covered: Boolean, content: @Composable () -> Unit) {
    var hasFocus by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(covered, hasFocus) { if (covered && hasFocus) focus.clearFocus(force = true) }
    CompositionLocalProvider(LocalFocusScreenActive provides (!covered && LocalFocusScreenActive.current)) {
        Box(
            Modifier
                .onFocusChanged { hasFocus = it.hasFocus }
                .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
                .focusGroup(),
            propagateMinConstraints = true,
        ) { content() }
    }
}

/**
 * One page, or a sheet, for controller focus. When it opens while a controller or keyboard is in use, focus goes to
 * its first control, or back to the control that had it when the page was left. [active] is false while the page
 * animates away, so it stops recording where focus is.
 */
@Composable
fun FocusScreen(active: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { FocusScreenState() }
    var saved by rememberSaveable { mutableStateOf<FloatArray?>(null) }
    val inputMode = LocalInputModeManager.current
    val requester = remember { FocusRequester() }
    state.active = active
    state.onSave = { saved = it }
    CompositionLocalProvider(LocalFocusScreen provides state, LocalFocusScreenActive provides (active && LocalFocusScreenActive.current)) {
        Box(
            modifier
                .onGloballyPositioned { state.coordinates = it }
                .onFocusChanged { state.hasFocus = it.hasFocus }
                .focusRequester(requester)
                .focusGroup(),
            propagateMinConstraints = true,
        ) { content() }
    }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        // Two frames: lists compose their rows and restore their scroll before a control is picked.
        withFrameNanos {}
        withFrameNanos {}
        // Compose may already have moved focus into the new page on its own, landing on the back button.
        val ownPick = state.hasFocus && state.last?.inBar != true
        if (!GamepadKeys.navActive || inputMode.inputMode != InputMode.Keyboard || ownPick) {
            state.picked = true
            return@LaunchedEffect
        }
        val node = saved?.let(state::nearest) ?: state.first()
        state.picked = true
        if (node?.requestFocus() != true) requester.requestFocus(FocusDirection.Enter)
    }
}
