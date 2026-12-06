package com.phonelauncher.app.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Space the launch progress card covers above the navigation bar, or 0 when it is hidden. */
val LocalLaunchCardHeight = compositionLocalOf { 0.dp }

/** Gap kept between a floating bar and the content scrolled under it. */
val FloatingBarGap = 16.dp

fun Modifier.reportHeight(density: Density, onHeight: (Dp) -> Unit): Modifier =
    onSizeChanged { onHeight(with(density) { it.height.toDp() }) }
