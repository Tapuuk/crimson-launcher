package com.phonelauncher.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** Stand-in rows for a list that isn't composed yet, laid out like the grouped rows that replace them. */
@Composable
fun ListSkeleton(modifier: Modifier = Modifier, rows: Int = 6) {
    Column(
        modifier.fillMaxSize().padding(horizontal = PageMargin, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(SegmentGap),
    ) {
        repeat(rows) { i ->
            val end = 20.dp
            val inner = 4.dp
            val shape = RoundedCornerShape(
                topStart = if (i == 0) end else inner,
                topEnd = if (i == 0) end else inner,
                bottomStart = if (i == rows - 1) end else inner,
                bottomEnd = if (i == rows - 1) end else inner,
            )
            Column(Modifier.fillMaxWidth().height(RowMinHeight).background(LauncherSurfaces.segment, shape)) {}
        }
    }
}
