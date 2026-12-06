package com.phonelauncher.app.ui.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R

/** Settings' "Show in hours": play time reads "51 h 20 min" instead of "2 d 3 h 20 min". */
val LocalGameTimeInHours = compositionLocalOf { false }

enum class TimeUnit { DAYS, HOURS, MINUTES }

/**
 * Play time as Prism shows it: minutes under an hour, then hours and minutes, then days, hours and minutes unless
 * [inHours]. [short] drops the smallest part once there are hours.
 */
fun gameTimeParts(ms: Long, inHours: Boolean, short: Boolean): List<Pair<TimeUnit, Long>> {
    val minutes = ms.coerceAtLeast(0) / 60_000
    val m = minutes % 60
    val totalHours = minutes / 60
    if (totalHours == 0L) return listOf(TimeUnit.MINUTES to m)
    val d = if (inHours) 0 else totalHours / 24
    val h = if (inHours) totalHours else totalHours % 24
    val parts = buildList {
        if (d > 0) add(TimeUnit.DAYS to d)
        if (h > 0 || d == 0L) add(TimeUnit.HOURS to h)
        if (m > 0) add(TimeUnit.MINUTES to m)
    }
    return if (short && parts.size > 1) parts.dropLast(1) else parts
}

@Composable
fun gameTimeText(ms: Long, short: Boolean = false, inHours: Boolean = LocalGameTimeInHours.current): String =
    gameTimeParts(ms, inHours, short).map { (unit, n) ->
        when (unit) {
            TimeUnit.DAYS -> stringResource(R.string.duration_days, n.toInt())
            TimeUnit.HOURS -> stringResource(R.string.duration_hours, n.toInt())
            TimeUnit.MINUTES -> stringResource(R.string.duration_minutes, n.toInt())
        }
    }.joinToString(" ")

/** Play time for an instance's "Played …" line, or null under a minute, where the line shows only when it was last played. */
@Composable
fun playedText(ms: Long, short: Boolean = false): String? = if (ms >= 60_000) gameTimeText(ms, short) else null
