package com.phonelauncher.engine.controls

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps controls off the parts of Minecraft's HUD that sit at fixed spots on the right: toasts at the top right and
 * the scoreboard sidebar at the middle of the right edge. Only controls marked [ControlButton.clearsHud] move: those
 * on the top edge move sideways, the rest up or down; Bedrock's right-hand cluster moves only as one block. Each keeps its order among the controls it shares a row or
 * column with, stays where it is when nothing is in the way, and moves no further than it has to.
 *
 * Boxes are left, top, right and bottom, in px.
 */
object HudRoom {
    /** A scoreboard of a title and three players, about 80 GUI px wide: twelve letters of name and a three-digit score. */
    const val SCOREBOARD_LINES = 3
    const val SCOREBOARD_WIDTH = 80
    private const val TOAST_WIDTH = 160
    private const val TOAST_HEIGHT = 32

    /** Where Minecraft draws a toast, in a [w] × [h] px window at GUI scale [gui]. */
    fun toast(w: Float, h: Float, gui: Int): FloatArray = floatArrayOf(w - TOAST_WIDTH * gui, 0f, w, (TOAST_HEIGHT * gui).toFloat())

    /** Where Minecraft draws a scoreboard of [SCOREBOARD_LINES] players: centred on the right edge, a little below the middle. */
    fun scoreboard(w: Float, h: Float, gui: Int): FloatArray {
        val lines = SCOREBOARD_LINES * 9
        val bottom = ceil(h / gui).toInt() / 2 + lines / 3
        return floatArrayOf(w - SCOREBOARD_WIDTH * gui, ((bottom - lines - 10) * gui).toFloat(), w, (bottom * gui).toFloat())
    }

    /**
     * Where the [shown] controls that clear the HUD go, given each one's own [box] in view px. The game window is
     * [windowW] × [windowH] px at [windowScale] window px per view px, with Minecraft's guiScale option [guiOption].
     * The FPS overlay's spot and the hotbar with the hearts and hunger above it are kept clear too. Controls in
     * [cluster] keep Bedrock's spots and never move one by one, only together as one block that keeps its shape:
     * off the hotbar where it would cover it, and off the toasts and the scoreboard too with [moveCluster]. Null when
     * a row or column can't be cleared.
     */
    fun forControls(
        shown: List<ControlButton>, box: (ControlButton) -> FloatArray, windowW: Int, windowH: Int, guiOption: Int,
        windowScale: Float, area: FloatArray, gap: Float, cluster: Set<String> = emptySet(), moveCluster: Boolean = false,
    ): Map<String, FloatArray>? {
        val clearing = shown.filter { it.clearsHud && it.kind != ControlKind.OVERLAY }
        val block = clearing.filter { it.id in cluster }
        val moving = clearing.filter { it.id !in cluster }
        if (windowW <= 0 || windowH <= 0) return emptyMap()
        val gui = Hotbar.guiScale(guiOption, windowW, windowH)
        val w = windowW.toFloat()
        val h = windowH.toFloat()
        val bar = Hotbar.bounds(windowW, windowH, gui)
        val toView = { e: FloatArray -> FloatArray(4) { e[it] / windowScale } }
        val hotbar = toView(floatArrayOf(bar[0], bar[1] - (bar[3] - bar[1]) * 1.8f, bar[2], bar[3]))
        val hud = listOf(toView(toast(w, h, gui)), toView(scoreboard(w, h, gui)), hotbar)
        val crosshair = toView(floatArrayOf(w / 2 - 0.08f * h, h / 2 - 0.08f * h, w / 2 + 0.08f * h, h / 2 + 0.08f * h))
        val sideways = moving.filter { it.alignY == Align.START }.map { it.id }.toSet()
        val own = moving.associate { it.id to box(it) }
        val others = shown.filter { it !in clearing }.map(box)
        var blockBoxes = block.associate { it.id to box(it) }
        if (blockBoxes.isNotEmpty()) {
            val all = blockBoxes.values
            val union = floatArrayOf(all.minOf { it[0] }, all.minOf { it[1] }, all.maxOf { it[2] }, all.maxOf { it[3] })
            // The hotbar always; the toasts and the scoreboard too when the player asked and there is room.
            val fixed = listOf(crosshair) + others + own.values
            val tries = (if (moveCluster) listOf(hud + fixed) else emptyList()) + listOf(listOf(hotbar) + fixed)
            // Up or down first, as a column would; across only when the column has no room; else it stays.
            val to = tries.firstNotNullOfOrNull { avoid ->
                listOf(false, true).firstNotNullOfOrNull { across ->
                    place(mapOf(BLOCK to union), if (across) setOf(BLOCK) else emptySet(), avoid, area, gap)?.getValue(BLOCK)
                }
            }
            if (to != null) {
                val dx = to[0] - union[0]
                val dy = to[1] - union[1]
                blockBoxes = blockBoxes.mapValues { (_, e) -> floatArrayOf(e[0] + dx, e[1] + dy, e[2] + dx, e[3] + dy) }
            }
        }
        if (moving.isEmpty()) return blockBoxes
        val placed = place(own, sideways, hud + others + blockBoxes.values, area, gap) ?: return null
        return placed + blockBoxes
    }

    private const val BLOCK = "\u0000cluster"

    /**
     * Minecraft's widest row along the top of a menu, the Create World tab bar: centred, 28 GUI px short of 400 or of
     * the window if narrower, and 24 GUI px tall. Titles and other screens' top rows fit inside it.
     */
    fun menuTop(w: Float, gui: Int): FloatArray {
        val bar = (min(400f, w / gui) - 28f) * gui
        return floatArrayOf((w - bar) / 2f, 0f, (w + bar) / 2f, 24f * gui)
    }

    /**
     * Where the [shown] menu controls that clear the HUD go while Minecraft shows a screen: along their row out of
     * [menuTop]. When the row has no room for all of them, those nearest the middle of the screen give way first and
     * map to null; the last one left moves down below the tab bar if it can't move sideways.
     */
    fun forMenus(
        shown: List<ControlButton>, box: (ControlButton) -> FloatArray, windowW: Int, windowH: Int, guiOption: Int,
        windowScale: Float, area: FloatArray, gap: Float,
    ): Map<String, FloatArray?> {
        val moving = shown.filter { it.clearsHud && it.kind != ControlKind.OVERLAY }
        if (windowW <= 0 || windowH <= 0 || moving.isEmpty()) return emptyMap()
        val gui = Hotbar.guiScale(guiOption, windowW, windowH)
        val top = menuTop(windowW.toFloat(), gui).let { e -> FloatArray(4) { e[it] / windowScale } }
        val others = shown.filter { it !in moving }.map(box)
        val mid = (area[0] + area[2]) / 2f
        val own = moving.associate { it.id to box(it) }
        val byEdge = own.keys.sortedByDescending { id -> own.getValue(id).let { abs((it[0] + it[2]) / 2f - mid) } }
        for (keep in byEdge.size downTo 1) {
            val kept = own.filterKeys { it in byEdge.take(keep) }
            val sideways = kept.filterValues { it[1] < top[3] }.keys
            // They stay on their own side of the tab bar rather than splitting across it.
            val right = kept.values.sumOf { (it[0] + it[2]).toDouble() } / 2 / kept.size > mid
            val side = if (right) floatArrayOf(max(area[0], top[2]), area[1], area[2], area[3]) else floatArrayOf(area[0], area[1], min(area[2], top[0]), area[3])
            val placed = place(kept, sideways, others + listOf(top), side, gap)
                ?: if (keep == 1) place(kept, emptySet(), others + listOf(top), area, gap) else null
            if (placed != null) return own.keys.associateWith { placed[it] }
        }
        return own.mapValues { it.value }
    }

    /**
     * The boxes of [moving] controls, moved clear of [blocked] (the HUD and the controls that stay put) within [area],
     * keeping [gap] px between controls and from what they avoid. Controls in [sideways] move along their
     * row; the rest along their column. Null when a row or column can't be cleared.
     */
    fun place(moving: Map<String, FloatArray>, sideways: Set<String>, blocked: List<FloatArray>, area: FloatArray, gap: Float): Map<String, FloatArray>? {
        val out = LinkedHashMap(moving)
        val rows = moving.filterKeys { it in sideways }
        val columns = moving.filterKeys { it !in sideways }
        for (group in groups(rows, horizontal = true)) {
            if (!settle(group, out, blocked + columns.values, horizontal = true, area[0], area[2], gap)) return null
        }
        val settledRows = out.filterKeys { it in sideways }.values
        for (group in groups(columns, horizontal = false)) {
            if (!settle(group, out, blocked + settledRows, horizontal = false, area[1], area[3], gap)) return null
        }
        return out
    }

    /**
     * The largest scale up to [most] at which [clears] holds, trying a little smaller each time and stopping at
     * [SMALLEST] of it; [most] when none does. Controls then shrink only as far as the HUD needs.
     */
    fun fit(most: Float, clears: (Float) -> Boolean): Float {
        var s = most
        while (s >= most * SMALLEST) {
            if (clears(s)) return s
            s -= most * STEP
        }
        return most
    }

    private const val STEP = 0.05f
    private const val SMALLEST = 0.6f

    /** Controls that share a row (or column): their spans across it overlap, directly or through others. */
    private fun groups(boxes: Map<String, FloatArray>, horizontal: Boolean): List<List<String>> {
        val (a, b) = if (horizontal) 1 to 3 else 0 to 2
        val left = boxes.keys.toMutableList()
        val out = ArrayList<List<String>>()
        while (left.isNotEmpty()) {
            val group = mutableListOf(left.removeAt(0))
            var grew = true
            while (grew) {
                grew = false
                val it = left.iterator()
                while (it.hasNext()) {
                    val id = it.next()
                    val box = boxes.getValue(id)
                    if (group.any { g -> boxes.getValue(g).let { o -> box[a] < o[b] && o[a] < box[b] } }) {
                        group += id
                        it.remove()
                        grew = true
                    }
                }
            }
            out += group
        }
        return out
    }

    private fun settle(ids: List<String>, out: MutableMap<String, FloatArray>, blocked: List<FloatArray>, horizontal: Boolean, from: Float, to: Float, gap: Float): Boolean {
        val (start, end) = if (horizontal) 0 to 2 else 1 to 3
        val (crossStart, crossEnd) = if (horizontal) 1 to 3 else 0 to 2
        val sorted = ids.sortedBy { out.getValue(it)[start] }
        val boxes = sorted.map { out.getValue(it) }
        val crossLo = boxes.minOf { it[crossStart] }
        val crossHi = boxes.maxOf { it[crossEnd] }
        val spans = blocked.filter { it[crossStart] < crossHi && crossLo < it[crossEnd] }
            .map { it[start] - gap to it[end] + gap }
            .sortedBy { it.first }
        val starts = boxes.map { it[start] }
        val sizes = boxes.map { it[end] - it[start] }
        val clear = starts.indices.none { i -> spans.any { (lo, hi) -> starts[i] < hi && lo < starts[i] + sizes[i] } }
        if (clear) return true
        val free = freeSpans(spans, from, to, gap)
        val placed = best(starts, sizes, free, gap) ?: return false
        for ((i, id) in sorted.withIndex()) {
            val box = out.getValue(id).copyOf()
            box[start] = placed[i]
            box[end] = placed[i] + sizes[i]
            out[id] = box
        }
        return true
    }

    private fun freeSpans(blocked: List<Pair<Float, Float>>, from: Float, to: Float, gap: Float): List<Pair<Float, Float>> {
        val free = ArrayList<Pair<Float, Float>>()
        var at = from + gap
        for ((lo, hi) in blocked) {
            if (lo > at) free += at to min(lo, to - gap)
            at = max(at, hi)
        }
        if (at < to - gap) free += at to to - gap
        return free.filter { it.second > it.first }
    }

    /** The starts closest to [starts], in order and [gap] apart, that fit in the [free] spans; null when none fit. */
    private fun best(starts: List<Float>, sizes: List<Float>, free: List<Pair<Float, Float>>, gap: Float): List<Float>? {
        var best: List<Float>? = null
        var cost = Float.MAX_VALUE
        fun assign(i: Int, from: Int, chosen: IntArray) {
            if (i == starts.size) {
                val p = fill(starts, sizes, free, chosen, gap) ?: return
                val c = p.indices.sumOf { abs(p[it] - starts[it]).toDouble() }.toFloat()
                if (c < cost) { cost = c; best = p }
                return
            }
            for (s in from until free.size) {
                chosen[i] = s
                assign(i + 1, s, chosen)
            }
        }
        assign(0, 0, IntArray(starts.size))
        return best
    }

    private fun fill(starts: List<Float>, sizes: List<Float>, free: List<Pair<Float, Float>>, span: IntArray, gap: Float): List<Float>? {
        val p = starts.toMutableList()
        for (s in span.distinct()) {
            val idx = span.indices.filter { span[it] == s }
            val (lo, hi) = free[s]
            var floor = lo
            for (i in idx) { p[i] = max(p[i], floor); floor = p[i] + sizes[i] + gap }
            var ceiling = hi
            for (i in idx.asReversed()) { p[i] = min(p[i], ceiling - sizes[i]); ceiling = p[i] - gap }
            if (p[idx.first()] < lo - 0.01f) return null
        }
        return p
    }
}
