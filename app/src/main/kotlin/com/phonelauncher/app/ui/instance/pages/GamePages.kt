package com.phonelauncher.app.ui.instance.pages

import androidx.compose.foundation.layout.Box
import com.phonelauncher.app.ui.components.ToolbarIcon
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Public
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.MenuEntry

enum class GamePage { WORLDS, SERVERS, SCREENSHOTS, NOTES }

@Composable
fun GamePagesButton(onPage: (GamePage) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val pick = { p: GamePage -> open = false; onPage(p) }
    Box {
        ToolbarIcon(Icons.Filled.MoreVert, stringResource(R.string.instance_pages), { open = true })
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = listOf(
                MenuEntry(stringResource(R.string.page_worlds), Icons.Filled.Public) { pick(GamePage.WORLDS) },
                MenuEntry(stringResource(R.string.page_servers), Icons.Filled.Dns) { pick(GamePage.SERVERS) },
                MenuEntry(stringResource(R.string.page_screenshots), Icons.Filled.PhotoLibrary) { pick(GamePage.SCREENSHOTS) },
                MenuEntry(stringResource(R.string.page_notes), Icons.Filled.EditNote) { pick(GamePage.NOTES) },
            ),
        )
    }
}
