package com.phonelauncher.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.Space

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val res = LocalResources.current
    // NOTICE is about 4 KB, so it is read in place. A background load's result sometimes never reached the
    // composition under Compose UI tests.
    val paragraphs = remember(res) {
        res.openRawResource(R.raw.notice).bufferedReader().use { it.readText() }
            .split(Regex("\n\\s*\n"))
            .map { para ->
                para.lines()
                    .filterNot { it.trim().matches(Regex("-{3,}")) }
                    .joinToString("\n")
                    .trim()
            }
            .filter { it.isNotBlank() }
    }
    PageScaffold(title = stringResource(R.string.settings_licenses), onBack = onBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Space.xl + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = Scale.WidePageMaxWidth).fillMaxSize(),
            ) {
                itemsIndexed(paragraphs) { i, para ->
                    SegmentedBox(Seg(i, paragraphs.size)) {
                        Text(para.trim(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}
