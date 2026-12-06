package com.phonelauncher.app.launch

enum class HangKind { QUIET_WHILE_LOADING, FROZEN }

/**
 * Tells a game that stopped making progress from one that is only slow. Fed one [Tick] per poll, so it keeps no clock. The loading window counts only time on screen.
 *
 * While the game is loading, a log that does not grow for [loadingQuietMs] is a hang, whether or not the loading
 * screen still draws. Once the title is up, the log is quiet for good reasons, so only frames that stop for
 * [frozenMs] count. Time while the game is off screen counts for neither, because Android stops its frames then.
 */
class HangDetector(
    private val loadingQuietMs: Long,
    private val frozenMs: Long,
    private val loadingWindowMs: Long,
) {
    class Tick(
        val dtMs: Long,
        val logGrew: Boolean,
        val framesFlowing: Boolean,
        val firstFrameSeen: Boolean,
        val titleReached: Boolean,
        val visible: Boolean,
    )

    private var sinceStartMs = 0L
    private var quietMs = 0L
    private var frozenForMs = 0L
    private var loadingRuleOff = false

    fun tick(t: Tick): HangKind? {
        if (!t.visible) {
            quietMs = 0
            frozenForMs = 0
            return null
        }
        sinceStartMs += t.dtMs
        quietMs = if (t.logGrew) 0 else quietMs + t.dtMs
        frozenForMs = if (!t.firstFrameSeen || t.framesFlowing) 0 else frozenForMs + t.dtMs
        val loading = !t.titleReached && sinceStartMs <= loadingWindowMs
        if (loading && !loadingRuleOff && quietMs >= loadingQuietMs && sinceStartMs - quietMs <= loadingWindowMs) {
            return HangKind.QUIET_WHILE_LOADING
        }
        if (!loading && frozenForMs >= frozenMs) return HangKind.FROZEN
        return null
    }

    /** The player chose to keep waiting: the quiet log no longer counts while loading, and both timers start over. */
    fun keepWaiting() {
        loadingRuleOff = true
        quietMs = 0
        frozenForMs = 0
    }
}
