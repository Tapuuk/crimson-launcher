package com.phonelauncher.app.ui.instance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.content.worlds.ServersDat
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.QuickPlay
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A world or server the game can open on start, with the name to show for it. */
data class JoinTarget(val target: QuickPlay, val label: String)

data class JoinTargets(val worlds: List<JoinTarget> = emptyList(), val servers: List<JoinTarget> = emptyList())

@HiltViewModel(assistedFactory = JoinTargetsViewModel.Factory::class)
class JoinTargetsViewModel @AssistedInject constructor(
    @Assisted instanceId: String,
    paths: LauncherPaths,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): JoinTargetsViewModel
    }

    private val gameDir = paths.gameDir(instanceId)
    private val _targets = MutableStateFlow(JoinTargets())
    val targets: StateFlow<JoinTargets> = _targets.asStateFlow()

    fun load() {
        viewModelScope.launch {
            _targets.value = withContext(io) {
                JoinTargets(
                    worlds = WorldStore(gameDir).list(sizes = false).filter { it.readable }.map { JoinTarget(QuickPlay.World(it.folder), it.name) },
                    servers = runCatching { ServersDat(gameDir).read() }.getOrDefault(emptyList()).filterNot { it.hidden }
                        .map { JoinTarget(QuickPlay.Server(it.address), it.name.ifBlank { it.address }) },
                )
            }
        }
    }
}

@Composable
fun joinOnLaunchLabel(target: QuickPlay?, targets: JoinTargets): String = when (target) {
    null -> stringResource(R.string.join_on_launch_off)
    is QuickPlay.World -> stringResource(R.string.join_on_launch_world, targets.worlds.firstOrNull { it.target == target }?.label ?: target.folder)
    is QuickPlay.Server -> stringResource(
        R.string.join_on_launch_server,
        targets.servers.firstOrNull { it.target == target }?.label ?: target.address,
    )
}

/** Prism's auto-join (S11): a settings row that opens a picker of this instance's worlds and servers. */
@Composable
fun JoinOnLaunchRow(current: QuickPlay?, targets: JoinTargets, canJoinWorlds: Boolean, onLoad: () -> Unit, onChange: (QuickPlay?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(onLoad) { onLoad() }
    SegmentedRow(
        seg = Seg.Single,
        headline = { Text(stringResource(R.string.join_on_launch)) },
        supporting = { Text(joinOnLaunchLabel(current, targets)) },
        leading = { IconBadge(Icons.Filled.Public) },
        onClick = { onLoad(); open = true },
    )
    if (open) {
        JoinOnLaunchSheet(
            current = current,
            targets = if (canJoinWorlds) targets else targets.copy(worlds = emptyList()),
            onPick = onChange,
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun JoinOnLaunchSheet(current: QuickPlay?, targets: JoinTargets, onPick: (QuickPlay?) -> Unit, onDismiss: () -> Unit) {
    BrickSheet(onDismiss, title = stringResource(R.string.join_on_launch), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hideAndRun = rememberHideAndRun()
        val pick = { target: QuickPlay? -> hideAndRun { onPick(target) } }
        Option(Seg.Single, stringResource(R.string.join_on_launch_off), null, current == null) { pick(null) }
        if (targets.worlds.isNotEmpty()) {
            GroupHeader(stringResource(R.string.page_worlds))
            targets.worlds.forEachIndexed { i, t ->
                Option(Seg(i, targets.worlds.size), t.label, Icons.Filled.Public, current == t.target) { pick(t.target) }
            }
        }
        if (targets.servers.isNotEmpty()) {
            GroupHeader(stringResource(R.string.page_servers))
            targets.servers.forEachIndexed { i, t ->
                Option(Seg(i, targets.servers.size), t.label, Icons.Filled.Dns, current == t.target) { pick(t.target) }
            }
        }
        if (targets.worlds.isEmpty() && targets.servers.isEmpty()) {
            Text(
                stringResource(R.string.join_on_launch_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.s),
            )
        }
    }
}

@Composable
private fun Option(seg: Seg, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector?, selected: Boolean, onClick: () -> Unit) {
    SegmentedPickRow(
        seg = seg,
        selected = selected,
        onClick = onClick,
        headline = { Text(label) },
        leading = icon?.let { { Icon(it, null) } },
    )
}
