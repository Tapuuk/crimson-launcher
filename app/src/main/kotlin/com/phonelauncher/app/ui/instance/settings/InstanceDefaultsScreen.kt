package com.phonelauncher.app.ui.instance.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.MIN_SCALE_PERCENT
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.engine.gameoptions.GamePreset

@Composable
fun InstanceDefaultsRoute(vm: InstanceDefaultsViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    InstanceDefaultsScreen(state, vm, onBack)
}

private enum class DefaultsDialog { MAX, MIN, SCALE, PRESET, FOV, BRIGHTNESS, GUI_SCALE, VIEW_BOBBING, AUTO_JUMP, SUSTAINED }

@Composable
fun InstanceDefaultsScreen(state: InstanceDefaultsUi, vm: InstanceDefaultsViewModel, onBack: () -> Unit) {
    var dialog by rememberSaveable { mutableStateOf<DefaultsDialog?>(null) }
    var sustainedWhy by rememberSaveable { mutableStateOf(false) }
    val d = state.defaults
    val selectedPreset = d.defaultPreset?.let { name -> GamePreset.entries.firstOrNull { it.name == name } }
    PageScaffold(title = stringResource(R.string.defaults_title), onBack = onBack) { padding ->
        if (state.loading) {
            LoadingBox(Modifier.padding(padding))
            return@PageScaffold
        }
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = 24.dp + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
            ) {
                item(key = "intro") {
                    Text(
                        stringResource(R.string.defaults_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                group(
                    "new-instance", { stringResource(R.string.defaults_new_instance_section) },
                    rows = listOf(
                        GroupRow("preset") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_presets),
                                body = selectedPreset?.let { presetLabel(it) } ?: stringResource(R.string.defaults_game_keep),
                                leading = { IconBadge(Icons.Filled.Tune) },
                                onClick = { dialog = DefaultsDialog.PRESET },
                            )
                        },
                    ),
                    first = true,
                )
                group(
                    "player", { stringResource(R.string.game_player) },
                    rows = listOf(
                        GroupRow("fov") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_fov),
                                body = d.defaultFov?.let { stringResource(R.string.game_fov_value, it) }
                                    ?: stringResource(R.string.defaults_game_default_value, stringResource(R.string.game_fov_value, 70)),
                                leading = { IconBadge(Icons.Filled.ZoomOutMap) },
                                onClick = { dialog = DefaultsDialog.FOV },
                            )
                        },
                        GroupRow("brightness") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_brightness),
                                body = d.defaultBrightnessPercent?.let { stringResource(R.string.percent, it) }
                                    ?: stringResource(R.string.defaults_game_default_value, stringResource(R.string.percent, 50)),
                                leading = { IconBadge(Icons.Filled.Brightness6) },
                                onClick = { dialog = DefaultsDialog.BRIGHTNESS },
                            )
                        },
                        GroupRow("gui-scale") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_gui_scale),
                                body = d.defaultGuiScale?.let { guiScaleLabel(it) }
                                    ?: stringResource(R.string.defaults_game_default_value, stringResource(R.string.game_gui_scale_auto)),
                                leading = { IconBadge(Icons.Filled.GridView) },
                                onClick = { dialog = DefaultsDialog.GUI_SCALE },
                            )
                        },
                        GroupRow("bobbing") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_view_bobbing),
                                body = triStateLabel(d.defaultViewBobbing, defaultOn = true),
                                leading = { IconBadge(Icons.Filled.Visibility) },
                                onClick = { dialog = DefaultsDialog.VIEW_BOBBING },
                            )
                        },
                        GroupRow("auto-jump") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.game_auto_jump),
                                body = triStateLabel(d.defaultAutoJump, defaultOn = false),
                                leading = { IconBadge(Icons.Filled.DirectionsRun) },
                                onClick = { dialog = DefaultsDialog.AUTO_JUMP },
                            )
                        },
                    ),
                )
                group(
                    "memory", { stringResource(R.string.instance_memory) },
                    rows = listOf(
                        GroupRow("max") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.instance_max_memory),
                                body = d.maxHeapMb?.let { megabytesText(it) } ?: stringResource(R.string.auto_value, megabytesText(state.heapAuto)),
                                leading = { IconBadge(Icons.Filled.Memory) },
                                onClick = { dialog = DefaultsDialog.MAX },
                            )
                        },
                        GroupRow("min") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.instance_min_memory),
                                body = d.minHeapMb?.let { megabytesText(it) } ?: stringResource(R.string.instance_min_memory_auto),
                                leading = { IconBadge(Icons.Filled.Memory) },
                                onClick = { dialog = DefaultsDialog.MIN },
                            )
                        },
                    ),
                )
                group(
                    "display", { stringResource(R.string.instance_display) },
                    rows = listOfNotNull(
                        GroupRow("scale") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.instance_resolution_scale),
                                body = d.resolutionScalePercent?.let { stringResource(R.string.percent, it) } ?: stringResource(R.string.auto_value, stringResource(R.string.percent, state.autoScalePercent)),
                                leading = { IconBadge(Icons.Filled.AspectRatio) },
                                onClick = { dialog = DefaultsDialog.SCALE },
                            )
                        },
                        if (state.sustainedSupported) {
                            GroupRow("sustained") { seg ->
                                SegmentedRow(
                                    seg, stringResource(R.string.sustained_performance),
                                    body = sustainedLabel(d.sustainedPerformance, state.autoSustained),
                                    leading = { IconBadge(Icons.Filled.Thermostat) },
                                    trailing = { InfoButton(onClick = { sustainedWhy = true }) },
                                    onClick = { dialog = DefaultsDialog.SUSTAINED },
                                )
                            }
                        } else {
                            null
                        },
                    ),
                )
                group(
                    "java", { stringResource(R.string.instance_java) },
                    rows = listOf(
                        GroupRow("args") { seg ->
                            SegmentedBox(seg) {
                                JavaArgsField(d.jvmArgs, stringResource(R.string.defaults_java_args), stringResource(R.string.defaults_java_args_hint), vm::setJavaArgs)
                            }
                        },
                        GroupRow("env") { seg -> SegmentedBox(seg) { EnvEditor(d.env, vm::setEnv) } },
                    ),
                )
            }
        }
    }
    when (dialog) {
        DefaultsDialog.MAX -> SliderDialog(
            title = stringResource(R.string.instance_max_memory),
            value = d.maxHeapMb,
            inherited = state.heapAuto,
            range = state.heapMin..maxOf(state.heapMax, state.heapMin + HeapPolicy.STEP_MB),
            step = HeapPolicy.STEP_MB,
            label = { megabytesText(it) },
            onSave = {
                vm.setMaxHeap(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.MIN -> SliderDialog(
            title = stringResource(R.string.instance_min_memory),
            value = d.minHeapMb,
            inherited = d.maxHeapMb ?: state.heapAuto,
            range = MIN_HEAP_MB..maxOf(d.maxHeapMb ?: state.heapAuto, MIN_HEAP_MB + HeapPolicy.STEP_MB),
            step = HeapPolicy.STEP_MB,
            label = { megabytesText(it) },
            onSave = {
                vm.setMinHeap(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.SCALE -> SliderDialog(
            title = stringResource(R.string.instance_resolution_scale),
            value = d.resolutionScalePercent,
            inherited = state.autoScalePercent,
            range = MIN_SCALE_PERCENT..100,
            step = 5,
            label = { stringResource(R.string.percent, it) },
            onSave = {
                vm.setResolutionScale(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.PRESET -> PresetPickDialog(
            selected = selectedPreset,
            recommended = state.recommendedPreset,
            onPick = {
                vm.setDefaultPreset(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.FOV -> SliderDialog(
            title = stringResource(R.string.game_fov),
            value = d.defaultFov,
            inherited = 70,
            range = 30..110,
            step = 1,
            label = { stringResource(R.string.game_fov_value, it) },
            onSave = {
                vm.setDefaultFov(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.BRIGHTNESS -> SliderDialog(
            title = stringResource(R.string.game_brightness),
            value = d.defaultBrightnessPercent,
            inherited = 50,
            range = 0..100,
            step = 5,
            label = { stringResource(R.string.percent, it) },
            onSave = {
                vm.setDefaultBrightness(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.GUI_SCALE -> ChoiceDialog(
            title = stringResource(R.string.game_gui_scale),
            options = listOf<Int?>(null, 0, 1, 2, 3, 4),
            selected = d.defaultGuiScale,
            label = { v -> v?.let { guiScaleLabel(it) } ?: stringResource(R.string.defaults_game_default_value, stringResource(R.string.game_gui_scale_auto)) },
            onPick = {
                vm.setDefaultGuiScale(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.VIEW_BOBBING -> ChoiceDialog(
            title = stringResource(R.string.game_view_bobbing),
            options = listOf<Boolean?>(null, true, false),
            selected = d.defaultViewBobbing,
            label = { v -> triStateLabel(v, defaultOn = true) },
            onPick = {
                vm.setDefaultViewBobbing(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.AUTO_JUMP -> ChoiceDialog(
            title = stringResource(R.string.game_auto_jump),
            options = listOf<Boolean?>(null, true, false),
            selected = d.defaultAutoJump,
            label = { v -> triStateLabel(v, defaultOn = false) },
            onPick = {
                vm.setDefaultAutoJump(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        DefaultsDialog.SUSTAINED -> ChoiceDialog(
            title = stringResource(R.string.sustained_performance),
            options = listOf<Boolean?>(null, true, false),
            selected = d.sustainedPerformance,
            label = { sustainedLabel(it, state.autoSustained) },
            onPick = {
                vm.setSustainedPerformance(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
    if (sustainedWhy) {
        WhySheet(
            title = stringResource(R.string.sustained_performance),
            reasons = listOf(stringResource(R.string.sustained_performance_why)),
            onDismiss = { sustainedWhy = false },
        )
    }
}

@Composable
private fun sustainedLabel(choice: Boolean?, auto: Boolean): String {
    val value = stringResource(if (choice ?: auto) R.string.defaults_on else R.string.defaults_off)
    return if (choice != null) value else stringResource(R.string.auto_value, value)
}

@Composable
private fun PresetPickDialog(selected: GamePreset?, recommended: GamePreset, onPick: (GamePreset?) -> Unit, onDismiss: () -> Unit) {
    val options = listOf<GamePreset?>(null) + GamePreset.entries
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.game_presets),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                options.forEachIndexed { i, preset ->
                    val title = preset?.let { presetLabel(it) } ?: stringResource(R.string.defaults_game_keep)
                    val body = preset?.let { p ->
                        val base = pluralStringResource(
                            R.plurals.game_preset_body,
                            p.chunks,
                            p.chunks,
                            p.fps,
                            stringResource(if (p.fancy) R.string.game_graphics_fancy else R.string.game_graphics_fast),
                        )
                        if (p == recommended) stringResource(R.string.game_preset_recommended, base) else base
                    }
                    SegmentedPickRow(
                        seg = Seg(i, options.size),
                        selected = selected == preset,
                        onClick = { onPick(preset) },
                        headline = { Text(title) },
                        supporting = body?.let { { Text(it) } },
                    )
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
    )
}

@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    BrickDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                options.forEachIndexed { i, option ->
                    SegmentedPickRow(
                        seg = Seg(i, options.size),
                        selected = selected == option,
                        onClick = { onPick(option) },
                        headline = { Text(label(option)) },
                    )
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
    )
}

@Composable
private fun presetLabel(preset: GamePreset): String = stringResource(
    when (preset) {
        GamePreset.BATTERY -> R.string.game_preset_battery
        GamePreset.BALANCED -> R.string.game_preset_balanced
        GamePreset.QUALITY -> R.string.game_preset_quality
        GamePreset.MAX -> R.string.game_preset_max
    },
)

@Composable
private fun guiScaleLabel(scale: Int): String =
    if (scale == 0) stringResource(R.string.game_gui_scale_auto) else scale.toString()

@Composable
private fun triStateLabel(value: Boolean?, defaultOn: Boolean): String = when (value) {
    true -> stringResource(R.string.defaults_on)
    false -> stringResource(R.string.defaults_off)
    null -> stringResource(
        R.string.defaults_game_default_value,
        stringResource(if (defaultOn) R.string.defaults_on else R.string.defaults_off),
    )
}

private const val MIN_HEAP_MB = 256
