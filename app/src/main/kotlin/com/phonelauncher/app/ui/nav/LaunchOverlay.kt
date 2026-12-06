package com.phonelauncher.app.ui.nav

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.phonelauncher.app.R
import com.phonelauncher.app.launch.CloseRunningGame
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.launch.HangKind
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.components.shortWindow
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.memoryWarningText
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.core.model.Account

class LaunchCallbacks(
    val onCancel: () -> Unit,
    val onTryNext: () -> Unit,
    val onKeepWaiting: () -> Unit,
    val onDismissFailure: () -> Unit,
    val onLog: (instanceId: String) -> Unit = {},
    /** Opens the Version page of the given instance, for Download all. */
    val onOpenVersion: (String) -> Unit = {},
    val onCloseRunning: () -> Unit = {},
    val onKeepRunning: () -> Unit = {},
    val onStopHung: () -> Unit = {},
    /** Brings the running game back to the foreground. */
    val onResume: () -> Unit = {},
    /** Starts the instance as the account picked when there was no default. */
    val onChooseAccount: (LaunchState.ChooseAccount, Account) -> Unit = { _, _ -> },
    /** Starts the instance although the pack needs more memory than the phone can give. */
    val onPlayAnyway: (LaunchState.LowMemory) -> Unit = {},
)

/** Full-screen loading while a game starts, compact bottom bar while playing, and launch dialogs; shown above every screen. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LaunchOverlay(
    state: LaunchState,
    cb: LaunchCallbacks,
    onCardHeight: (Dp) -> Unit = {},
    closeAsk: CloseRunningGame? = null,
    viewingLog: Boolean = false,
) {
    val showFullScreenLoading = (state is LaunchState.Working ||
        state is LaunchState.NoPicture ||
        (state is LaunchState.Hung && state.kind == HangKind.QUIET_WHILE_LOADING)) && !viewingLog
    var lastWorking by remember { mutableStateOf<LaunchState.Working?>(null) }
    if (state is LaunchState.Working) lastWorking = state

    val playing = state as? LaunchState.Playing
    var lastPlaying by remember { mutableStateOf<LaunchState.Playing?>(null) }
    if (playing != null) lastPlaying = playing

    val density = LocalDensity.current
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(playing == null) { if (playing == null) onCardHeight(0.dp) }

    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showFullScreenLoading, state is LaunchState.Working) {
        if (!showFullScreenLoading || state !is LaunchState.Working) confirmCancel = false
    }

    val preLaunch = state is LaunchState.Working && state.step in preLaunchSteps
    BackHandler(enabled = showFullScreenLoading && state is LaunchState.Working) {
        if (preLaunch) cb.onCancel() else confirmCancel = true
    }

    AnimatedVisibility(
        visible = showFullScreenLoading,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.defaultEffectsSpec()),
    ) {
        val working = (state as? LaunchState.Working) ?: lastWorking
        val instanceId = working?.instanceId
            ?: (state as? LaunchState.NoPicture)?.instanceId
            ?: (state as? LaunchState.Hung)?.instanceId
        val instanceName = working?.instanceName
            ?: (state as? LaunchState.NoPicture)?.instanceName
            ?: (state as? LaunchState.Hung)?.instanceName
            ?: ""
        val status = working?.let { workingStatus(it) }.orEmpty()
        FullScreenLaunchLoading(
            instanceName = instanceName,
            status = status,
            onLog = instanceId?.let { id -> { cb.onLog(id) } },
            onCancel = cb.onCancel,
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = playing != null,
            enter = AppMotion.riseIn(),
            exit = AppMotion.sinkOut(),
        ) {
            val shown = playing ?: lastPlaying ?: return@AnimatedVisibility
            BrickCard(
                tone = Tone.Accent,
                onClick = cb.onResume,
                contentPadding = Space.l,
                shadowElevation = 0.dp,
                modifier = Modifier
                    .navigationBarsPadding()
                    .reportHeight(density) { if (playing != null) onCardHeight(it) }
                    .padding(Space.l)
                    .widthIn(max = Scale.NarrowPageMaxWidth)
                    .fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.SportsEsports,
                        contentDescription = null,
                        modifier = Modifier.size(Scale.Logo),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.size(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(shown.instanceName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val status = when {
                            shown.turnedOff > 0 -> pluralStringResource(R.plurals.phonesafe_disabled_count, shown.turnedOff, shown.turnedOff)
                            shown.memoryRaisedMb != null -> stringResource(R.string.launch_memory_playing, shown.memoryRaisedMb)
                            else -> stringResource(R.string.launch_playing)
                        }
                        Text(status, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.size(Space.s))
                    IconAction(Icons.AutoMirrored.Filled.Notes, stringResource(R.string.logs_minecraft_log), { cb.onLog(shown.instanceId) }, place = IconPlace.Segment)
                    Spacer(Modifier.size(Space.xs))
                    IconAction(
                        Icons.Filled.Stop,
                        stringResource(R.string.launch_stop),
                        cb.onCancel,
                        place = IconPlace.Segment,
                    )
                }
            }
        }
    }

    if (confirmCancel) {
        BrickDialog(
            onDismissRequest = { confirmCancel = false },
            title = stringResource(R.string.cancel),
            confirmButton = {
                DialogButton(stringResource(R.string.launch_stop), { confirmCancel = false; cb.onCancel() }, destructive = true)
            },
            dismissButton = {
                DialogButton(stringResource(R.string.launch_keep_waiting), { confirmCancel = false })
            },
        )
    }

    if (closeAsk != null) {
        BrickDialog(
            onDismissRequest = cb.onKeepRunning,
            title = stringResource(R.string.launch_close_running_title),
            text = {
                Text(
                    closeAsk.runningName?.let { stringResource(R.string.launch_close_running_named, it) }
                        ?: stringResource(R.string.launch_close_running_body),
                )
            },
            confirmButton = { DialogButton(stringResource(R.string.launch_close_running_confirm), cb.onCloseRunning, destructive = true) },
            dismissButton = { DialogButton(stringResource(R.string.launch_keep_running), cb.onKeepRunning) },
        )
    }
    when (state) {
        is LaunchState.NoPicture -> BrickDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = stringResource(R.string.launch_no_picture_title),
            text = {
                Text(
                    if (state.next != null) stringResource(R.string.launch_no_picture_body, graphicsModeName(state.current), graphicsModeName(state.next))
                    else stringResource(R.string.launch_no_picture_last, graphicsModeName(state.current)),
                )
            },
            confirmButton = {
                if (state.next != null) DialogButton(stringResource(R.string.launch_try_mode, graphicsModeName(state.next)), cb.onTryNext)
                else DialogButton(stringResource(R.string.launch_keep_waiting), cb.onKeepWaiting)
            },
            dismissButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    if (state.next != null) DialogButton(stringResource(R.string.launch_keep_waiting), cb.onKeepWaiting)
                    DialogButton(stringResource(R.string.launch_stop), cb.onCancel)
                }
            },
        )
        is LaunchState.Hung -> BrickDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = stringResource(R.string.launch_hung_title),
            text = {
                Text(stringResource(if (state.kind == HangKind.QUIET_WHILE_LOADING) R.string.launch_hung_loading else R.string.launch_hung_frozen))
            },
            confirmButton = { DialogButton(stringResource(R.string.launch_stop), cb.onStopHung, destructive = true) },
            dismissButton = { DialogButton(stringResource(R.string.launch_keep_waiting), cb.onKeepWaiting) },
        )
        is LaunchState.Failed -> BrickDialog(
            onDismissRequest = cb.onDismissFailure,
            title = stringResource(R.string.launch_failed_title),
            text = {
                Text(
                    when (state.reason) {
                        FailReason.WORLD_GONE -> stringResource(R.string.launch_failed_world_gone, state.detail.orEmpty())
                        FailReason.PREPARE_FAILED -> state.detail ?: stringResource(R.string.launch_failed_prepare)
                        FailReason.NO_INSTANCE -> stringResource(R.string.launch_failed_no_instance)
                        FailReason.INSTALLING -> stringResource(R.string.launch_failed_installing)
                        FailReason.NOT_INSTALLED -> stringResource(R.string.launch_failed_not_installed)
                        FailReason.UPDATE_BROKEN -> stringResource(R.string.launch_failed_update_broken)
                        FailReason.NO_RUNTIME -> stringResource(R.string.launch_failed_no_runtime)
                        FailReason.FILES_OUT_OF_STEP -> stringResource(R.string.launch_failed_files_out_of_step)
                        FailReason.ENGINE_ERROR -> stringResource(R.string.launch_failed_engine)
                        FailReason.ACCOUNT_CHECK_FAILED -> stringResource(R.string.launch_failed_account_check, state.detail.orEmpty())
                    },
                )
            },
            confirmButton = {
                if (state.reason in needsDownloadAll) {
                    DialogButton(stringResource(R.string.version_download_all), { cb.onOpenVersion(state.instanceId) })
                } else {
                    DialogButton(stringResource(R.string.close), cb.onDismissFailure)
                }
            },
            dismissButton = if (state.reason in needsDownloadAll) ({ DialogButton(stringResource(R.string.close), cb.onDismissFailure) }) else null,
        )
        is LaunchState.LowMemory -> BrickDialog(
            onDismissRequest = cb.onDismissFailure,
            title = stringResource(R.string.launch_low_memory_title),
            text = { Text(memoryWarningText(state.shortfall)) },
            confirmButton = { DialogButton(stringResource(R.string.launch_play_anyway), { cb.onPlayAnyway(state) }, destructive = true) },
            dismissButton = { DialogButton(stringResource(R.string.cancel), cb.onDismissFailure) },
        )
        is LaunchState.ChooseAccount -> ChooseAccountDialog(state, onPick = { cb.onChooseAccount(state, it) }, onDismiss = cb.onDismissFailure)
        else -> Unit
    }
}

private val preLaunchSteps = setOf(
    LaunchStep.WAITING_FOR_CHANGE,
    LaunchStep.CHECKING_ACCOUNT,
    LaunchStep.PICKING_SETTINGS,
)

@Composable
private fun workingStatus(shown: LaunchState.Working): String = when {
    shown.crashedRenderer != null && shown.graphicsMode != null -> stringResource(R.string.launch_renderer_crashed)
    shown.memoryRaisedMb != null && shown.turnedOff == 0 && shown.step != LaunchStep.RAISING_MEMORY ->
        stringResource(R.string.launch_memory_again, shown.memoryRaisedMb)
    shown.turnedOff > 0 && shown.step != LaunchStep.TURNING_OFF_MODS ->
        pluralStringResource(R.plurals.phonesafe_starting_again, shown.turnedOff, shown.turnedOff)
    shown.skippedPick != null -> stringResource(R.string.launch_pick_cant_run, graphicsModeName(shown.skippedPick.renderer), shown.skippedPick.minecraftVersion)
    else -> stepText(shown.step, shown.waitingFor)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FullScreenLaunchLoading(
    instanceName: String,
    status: String,
    onLog: (() -> Unit)?,
    onCancel: () -> Unit,
) {
    val swap = AppMotion.fadeThrough()
    val short = shortWindow()
    val stackActions = LocalDensity.current.fontScale > 1.3f
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        color = LauncherSurfaces.page,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = Space.xl, vertical = Space.l),
            contentAlignment = Alignment.Center,
        ) {
            if (short) {
                Row(
                    Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Space.xl),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ContainedLoadingIndicator(
                            Modifier.size(48.dp),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            indicatorColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.size(Space.m))
                        Text(
                            instanceName,
                            style = MaterialTheme.typography.headlineSmallEmphasized,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.size(Space.xs))
                        AnimatedContent(targetState = status, transitionSpec = { swap }, label = "launchStep", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { s ->
                            Text(
                                s,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.size(Space.m))
                        LinearWavyProgressIndicator(
                            Modifier.fillMaxWidth(),
                            color = LauncherColors.accentText,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                    Column(
                        Modifier.width(220.dp),
                        verticalArrangement = Arrangement.spacedBy(Space.s),
                    ) {
                        if (onLog != null) {
                            SecondaryButton(
                                stringResource(R.string.logs_minecraft_log),
                                onLog,
                                Modifier.fillMaxWidth(),
                                icon = Icons.AutoMirrored.Filled.Notes,
                            )
                        }
                        SecondaryButton(
                            stringResource(R.string.cancel),
                            onCancel,
                            Modifier.fillMaxWidth(),
                            destructive = true,
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.weight(1f))
                    ContainedLoadingIndicator(
                        Modifier.size(64.dp),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        indicatorColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.size(Space.xl))
                    Text(
                        instanceName,
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.size(Space.s))
                    AnimatedContent(targetState = status, transitionSpec = { swap }, label = "launchStep", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { s ->
                        Text(
                            s,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.size(Space.l))
                    LinearWavyProgressIndicator(
                        Modifier.fillMaxWidth(),
                        color = LauncherColors.accentText,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Spacer(Modifier.weight(1f))
                    if (stackActions) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                            if (onLog != null) {
                                SecondaryButton(
                                    stringResource(R.string.logs_minecraft_log),
                                    onLog,
                                    Modifier.fillMaxWidth(),
                                    icon = Icons.AutoMirrored.Filled.Notes,
                                )
                            }
                            SecondaryButton(
                                stringResource(R.string.cancel),
                                onCancel,
                                Modifier.fillMaxWidth(),
                                destructive = true,
                            )
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            if (onLog != null) {
                                SecondaryButton(
                                    stringResource(R.string.logs_minecraft_log),
                                    onLog,
                                    Modifier.weight(1f),
                                    icon = Icons.AutoMirrored.Filled.Notes,
                                )
                            }
                            SecondaryButton(
                                stringResource(R.string.cancel),
                                onCancel,
                                Modifier.weight(1f),
                                destructive = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val needsDownloadAll = setOf(FailReason.FILES_OUT_OF_STEP, FailReason.NOT_INSTALLED)

@Composable
private fun stepText(step: LaunchStep, waitingFor: EditKind?): String = when (step) {
    LaunchStep.WAITING_FOR_CHANGE -> stringResource(
        when (waitingFor) {
            EditKind.WORLDS -> R.string.launch_waiting_worlds
            EditKind.SERVERS -> R.string.launch_waiting_servers
            EditKind.INSTALL -> R.string.launch_waiting_install
            EditKind.CONTENT, null -> R.string.launch_waiting_content
        },
    )
    LaunchStep.CHECKING_ACCOUNT -> stringResource(R.string.launch_step_account)
    LaunchStep.PICKING_SETTINGS -> stringResource(R.string.launch_step_settings)
    LaunchStep.STARTING -> stringResource(R.string.launch_step_starting)
    LaunchStep.WAITING_FOR_PICTURE -> stringResource(R.string.launch_step_picture)
    LaunchStep.UPDATING_MODS -> stringResource(R.string.phonesafe_update_step)
    LaunchStep.TURNING_OFF_MODS -> stringResource(R.string.phonesafe_step)
    LaunchStep.RAISING_MEMORY -> stringResource(R.string.launch_step_memory)
    LaunchStep.FIXING_CAUSE -> stringResource(R.string.launch_step_fix_cause)
}
