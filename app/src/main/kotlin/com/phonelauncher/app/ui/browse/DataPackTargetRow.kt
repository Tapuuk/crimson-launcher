package com.phonelauncher.app.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space

/** Which world chosen data packs go into, or all of them when a mod loads a global folder. [onOpen] runs as the list opens. */
@Composable
fun DataPackTargetRow(
    targets: List<DataPackTarget>,
    chosen: DataPackTarget?,
    onChoose: (DataPackTarget) -> Unit,
    header: String = stringResource(R.string.datapack_install_into),
    onOpen: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        GroupHeader(header)
        if (targets.isEmpty()) {
            Text(
                stringResource(R.string.datapack_no_world),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = Space.s),
            )
            return@Column
        }
        var open by remember { mutableStateOf(false) }
        val many = targets.size > 1
        val folders = targets.count { it is DataPackTarget.AllWorlds } > 1
        Box {
            SegmentedRow(
                seg = Seg(0, 1),
                headline = { Text(chosen?.let { title(it, folders) }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supporting = chosen?.let { { Text(body(it), maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                leading = { Icon(if (chosen is DataPackTarget.AllWorlds) Icons.Filled.Public else Icons.Filled.Terrain, null) },
                trailing = if (many) {
                    { Icon(Icons.Filled.UnfoldMore, null) }
                } else {
                    null
                },
                onClick = if (many) {
                    {
                        onOpen()
                        open = true
                    }
                } else {
                    null
                },
            )
            ExpressiveMenu(
                expanded = open,
                onDismissRequest = { open = false },
                entries = targets.map { t ->
                    MenuEntry(title(t, folders), selected = t == chosen) {
                        open = false
                        onChoose(t)
                    }
                },
            )
        }
    }
}

/** With [folders], several all-worlds folders are told apart by their path. */
@Composable
private fun title(target: DataPackTarget, folders: Boolean): String = when (target) {
    is DataPackTarget.AllWorlds -> if (folders) stringResource(R.string.datapack_all_worlds_in, target.path) else stringResource(R.string.datapack_all_worlds)
    is DataPackTarget.World -> target.name
}

@Composable
private fun body(target: DataPackTarget): String = when (target) {
    is DataPackTarget.AllWorlds -> target.mod?.let { stringResource(R.string.datapack_all_worlds_body, target.path, it) } ?: stringResource(R.string.datapack_all_worlds_unloaded)
    is DataPackTarget.World -> stringResource(R.string.datapack_world_body, target.folder)
}
