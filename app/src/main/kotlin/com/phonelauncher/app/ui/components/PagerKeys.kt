package com.phonelauncher.app.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.launch

/**
 * Makes a full-screen pager one focus stop: left and right on the D-pad or arrow keys turn its pages there, and L1
 * and R1 turn them from anywhere in the window. Its ring falls outside the screen, so the page itself shows focus.
 */
@Composable
fun Modifier.pagerKeys(pager: PagerState): Modifier {
    val scope = rememberCoroutineScope()
    val turn = { by: Int ->
        val next = (pager.targetPage + by).coerceIn(0, (pager.pageCount - 1).coerceAtLeast(0))
        if (next != pager.targetPage) scope.launch { pager.animateScrollToPage(next) }
    }
    val window = LocalView.current.rootView
    val live = LocalFocusScreenActive.current
    DisposableEffect(window, live, pager) {
        val unregister = if (live) TabShortcuts.register(window) { turn(it) } else ({})
        onDispose { unregister() }
    }
    return this
        .onKeyEvent { e ->
            val by = when (e.key) {
                Key.DirectionLeft -> -1
                Key.DirectionRight -> 1
                else -> return@onKeyEvent false
            }
            if (e.type == KeyEventType.KeyDown) turn(by)
            true
        }
        .focusRing(RectangleShape)
        .focusable()
}
