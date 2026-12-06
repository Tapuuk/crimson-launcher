package com.phonelauncher.app.ui.instance.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.Graphics
import com.phonelauncher.engine.gameoptions.Clouds
import com.phonelauncher.engine.gameoptions.PlayerOption
import com.phonelauncher.engine.gameoptions.PresetKey
import com.phonelauncher.engine.gameoptions.PresetSelection
import com.phonelauncher.engine.gameoptions.PresetValues
import kotlin.math.roundToInt

class GameSettingsActions(
    val onPreset: (GamePreset) -> Unit = {},
    val onCustom: () -> Unit = {},
    val onSettings: ((PresetValues) -> PresetValues) -> Unit = {},
    val onResolution: (Int) -> Unit = {},
    val onFov: (Int) -> Unit = {},
    val onFraction: (PlayerOption, Double) -> Unit = { _, _ -> },
    val onGuiScale: (Int) -> Unit = {},
    val onFlag: (PlayerOption, Boolean) -> Unit = { _, _ -> },
)

/** The Game tab of an instance: it owns its view model, and tells the page when instance settings changed. */
@Composable
fun GameSettingsPane(instanceId: String, bottomSpace: Dp, onMessage: (String) -> Unit, onEdited: () -> Unit) {
    val vm = hiltViewModel<GameSettingsViewModel, GameSettingsViewModel.Factory>(key = "game-$instanceId", creationCallback = { it.create(instanceId) })
    val ui by vm.state.collectAsStateWithLifecycle()
    val busy = stringResource(R.string.game_locked_message)
    val instanceBusy = stringResource(R.string.content_instance_busy)
    val failed = stringResource(R.string.instance_save_failed)
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose {}
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                GameSettingsEvent.Edited -> onEdited()
                is GameSettingsEvent.Busy -> onMessage(if (e.gameRunning) busy else instanceBusy)
                GameSettingsEvent.Failed -> onMessage(failed)
            }
        }
    }
    val actions = remember(vm) {
        GameSettingsActions(vm::applyPreset, vm::pickCustom, vm::editSettings, vm::setResolution, vm::setFov, vm::setFraction, vm::setGuiScale, vm::setFlag)
    }
    GameSettingsTab(ui, actions, bottomSpace)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GameSettingsTab(ui: GameSettingsUi, actions: GameSettingsActions, bottomSpace: Dp) {
    var confirmFabulous by rememberSaveable { mutableStateOf(false) }
    val player = ui.player
    val editable = !ui.locked
    LazyColumn(
        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = 4.dp, bottom = bottomSpace),
        verticalArrangement = Arrangement.spacedBy(SegmentGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (ui.loading) return@LazyColumn
        if (!ui.supported || player == null) {
            item(key = "unsupported") {
                NoticeCard(Icons.Filled.Info, stringResource(R.string.game_unsupported_title), body = stringResource(R.string.game_unsupported_body))
            }
            return@LazyColumn
        }
        if (ui.locked) {
            item(key = "locked") {
                NoticeCard(Icons.Filled.Warning, stringResource(R.string.game_locked_title), body = stringResource(R.string.game_locked_body), tone = Tone.Warning)
            }
        }
        item(key = "presets-header") { GroupHeader(stringResource(R.string.game_presets), first = true) }
        item(key = "presets-state") {
            Text(
                when (ui.selection) {
                    PresetSelection.Custom -> stringResource(R.string.game_custom_hint)
                    PresetSelection.None -> stringResource(R.string.game_preset_unset_body)
                    is PresetSelection.Named -> stringResource(R.string.game_preset_hint)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Space.s),
            )
        }
        GamePreset.entries.forEachIndexed { i, preset ->
            item(key = "preset-${preset.name}") {
                val body = pluralStringResource(
                    R.plurals.game_preset_body,
                    preset.chunks,
                    preset.chunks,
                    preset.fps,
                    stringResource(if (preset.fancy) R.string.game_graphics_fancy else R.string.game_graphics_fast),
                )
                SegmentedPickRow(
                    seg = Seg(i, PRESET_ROWS),
                    selected = ui.selection == PresetSelection.Named(preset),
                    onClick = { actions.onPreset(preset) },
                    headline = { Text(stringResource(presetName(preset))) },
                    supporting = { Text(if (preset == ui.recommended) stringResource(R.string.game_preset_recommended, body) else body) },
                    leading = { IconBadge(presetIcon(preset), modifier = Modifier.alpha(if (editable) 1f else 0.38f)) },
                    enabled = editable,
                )
            }
        }
        item(key = "preset-custom") {
            SegmentedPickRow(
                seg = Seg(PRESET_ROWS - 1, PRESET_ROWS),
                selected = ui.selection == PresetSelection.Custom,
                onClick = actions.onCustom,
                headline = { Text(stringResource(R.string.game_preset_custom)) },
                supporting = { Text(stringResource(R.string.game_preset_custom_card_body)) },
                leading = { IconBadge(Icons.Filled.Tune, modifier = Modifier.alpha(if (editable) 1f else 0.38f)) },
                enabled = editable,
            )
        }
        item(key = "options-header") { GroupHeader(stringResource(R.string.game_graphics)) }
        if (!ui.selection.editable) {
            item(key = "options-locked") {
                Text(
                    stringResource(R.string.game_options_locked),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Space.s),
                )
            }
        }
        presetOptions(ui, actions) { confirmFabulous = true }
        item(key = "player-header") { GroupHeader(stringResource(R.string.game_player)) }
        item(key = "fov") {
            SliderRow(
                seg = Seg.Single,
                title = stringResource(R.string.game_fov),
                value = player.fovDegrees,
                revision = ui.revision,
                range = GameOptionsFile.FOV_RANGE.first..GameOptionsFile.FOV_RANGE.last,
                valueText = { stringResource(R.string.game_fov_value, it) },
                onCommit = actions.onFov,
                enabled = editable,
            )
        }
        player.fovEffects?.let { effects ->
            item(key = "fov-effects") {
                SliderRow(
                    seg = Seg.Single,
                    title = stringResource(R.string.game_fov_effects),
                    value = (effects * 100).roundToInt(),
                    revision = ui.revision,
                    range = 0..100,
                    valueText = { stringResource(R.string.percent, it) },
                    onCommit = { actions.onFraction(PlayerOption.FOV_EFFECTS, it / 100.0) },
                    enabled = editable,
                )
            }
        }
        player.screenEffects?.let { effects ->
            item(key = "screen-effects") {
                SliderRow(
                    seg = Seg.Single,
                    title = stringResource(R.string.game_screen_effects),
                    value = (effects * 100).roundToInt(),
                    revision = ui.revision,
                    range = 0..100,
                    valueText = { stringResource(R.string.percent, it) },
                    onCommit = { actions.onFraction(PlayerOption.SCREEN_EFFECTS, it / 100.0) },
                    enabled = editable,
                )
            }
        }
        item(key = "brightness") {
            SliderRow(
                seg = Seg.Single,
                title = stringResource(R.string.game_brightness),
                value = (player.brightness * 100).roundToInt(),
                revision = ui.revision,
                range = 0..100,
                valueText = { stringResource(R.string.percent, it) },
                onCommit = { actions.onFraction(PlayerOption.BRIGHTNESS, it / 100.0) },
                enabled = editable,
            )
        }
        item(key = "gui-scale") {
            SliderRow(
                seg = Seg.Single,
                title = stringResource(R.string.game_gui_scale),
                value = player.guiScale.coerceAtMost(MAX_GUI_SCALE),
                revision = ui.revision,
                range = 0..MAX_GUI_SCALE,
                valueText = { if (it == 0) stringResource(R.string.game_gui_scale_auto) else it.toString() },
                onCommit = actions.onGuiScale,
                enabled = editable,
            )
        }
        item(key = "view-bobbing") {
            SegmentedSwitchRow(
                seg = Seg(0, if (player.autoJump != null) 2 else 1),
                title = stringResource(R.string.game_view_bobbing),
                checked = player.viewBobbing,
                onCheckedChange = { actions.onFlag(PlayerOption.VIEW_BOBBING, it) },
                enabled = editable,
            )
        }
        player.autoJump?.let { jump ->
            item(key = "auto-jump") {
                SegmentedSwitchRow(
                    seg = Seg(1, 2),
                    title = stringResource(R.string.game_auto_jump),
                    checked = jump,
                    onCheckedChange = { actions.onFlag(PlayerOption.AUTO_JUMP, it) },
                    enabled = editable,
                )
            }
        }
    }
    if (confirmFabulous) {
        BrickDialog(
            onDismissRequest = { confirmFabulous = false },
            title = stringResource(R.string.game_fabulous_title),
            text = { Text(stringResource(R.string.game_fabulous_body)) },
            confirmButton = {
                DialogButton(stringResource(R.string.game_fabulous_confirm), {
                    confirmFabulous = false
                    actions.onSettings { it.copy(graphics = Graphics.FABULOUS) }
                })
            },
            dismissButton = { DialogButton(stringResource(R.string.cancel), { confirmFabulous = false }) },
        )
    }
}

private const val MAX_GUI_SCALE = 6
private const val PRESET_ROWS = 5

private fun presetName(p: GamePreset) = when (p) {
    GamePreset.BATTERY -> R.string.game_preset_battery
    GamePreset.BALANCED -> R.string.game_preset_balanced
    GamePreset.QUALITY -> R.string.game_preset_quality
    GamePreset.MAX -> R.string.game_preset_max
}

private fun presetIcon(p: GamePreset) = when (p) {
    GamePreset.BATTERY -> Icons.Filled.BatterySaver
    GamePreset.BALANCED -> Icons.Filled.AutoAwesome
    GamePreset.QUALITY -> Icons.Filled.HighQuality
    GamePreset.MAX -> Icons.Filled.Bolt
}

private fun graphicsName(g: Graphics) = when (g) {
    Graphics.FAST -> R.string.game_graphics_fast
    Graphics.FANCY -> R.string.game_graphics_fancy
    Graphics.FABULOUS -> R.string.game_graphics_fabulous
}

/** A row with a title, the value in large type and a slider; the value is stored when the finger lifts. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SliderRow(
    seg: Seg,
    title: String,
    value: Int,
    revision: Long,
    range: IntRange,
    valueText: @Composable (Int) -> String,
    onCommit: (Int) -> Unit,
    enabled: Boolean,
    body: String? = null,
    step: Int = 1,
) {
    var dragging by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Int?>(null) }
    var pendingRevision by remember { mutableLongStateOf(-1L) }
    var slider by remember { mutableFloatStateOf(value.toFloat()) }
    LaunchedEffect(value, revision) {
        if (pending != null && (pending == value || revision != pendingRevision)) {
            pending = null
        }
    }
    if (!dragging && pending == null) slider = value.toFloat()
    val shown = slider.roundToInt()
    val text = valueText(shown)
    SegmentedBox(seg) {
        Row {
            Text(title, style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
            Text(text, style = MaterialTheme.typography.titleMediumEmphasized, color = LauncherColors.accentText)
        }
        if (body != null) {
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LauncherSlider(
            value = slider,
            onValueChange = {
                dragging = true
                pending = null
                slider = (((it - range.first) / step).roundToInt() * step + range.first).coerceIn(range).toFloat()
            },
            onValueChangeFinished = {
                val target = slider.roundToInt().coerceIn(range)
                dragging = false
                if (target != value) {
                    pending = target
                    pendingRevision = revision
                    onCommit(target)
                }
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            name = title,
            valueText = text,
            enabled = enabled,
        )
        Row {
            Text(valueText(range.first), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(valueText(range.last), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One row per preset-owned option the version has: locked and showing the preset's values until Custom is picked. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyListScope.presetOptions(ui: GameSettingsUi, actions: GameSettingsActions, onFabulous: () -> Unit) {
    val v = ui.settings
    val has = ui.available
    val on = ui.optionsEditable
    val edit = actions.onSettings
    val rev = ui.revision

    if (PresetKey.GRAPHICS in has) item(key = "opt-graphics") {
        ChoiceRow(
            title = stringResource(R.string.game_graphics),
            options = Graphics.entries.map { Choice(it, stringResource(graphicsName(it))) },
            selected = v.graphics,
            onSelect = { if (it == Graphics.FABULOUS) onFabulous() else edit { s -> s.copy(graphics = it) } },
            enabled = on,
        )
    }
    if (PresetKey.RENDER_DISTANCE in has) item(key = "opt-render-distance") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_render_distance), v.renderDistance, rev, 2..32,
            { pluralStringResource(R.plurals.game_opt_chunks, it, it) }, { n -> edit { it.copy(renderDistance = n) } }, on)
    }
    if (PresetKey.SIMULATION_DISTANCE in has) item(key = "opt-simulation-distance") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_simulation_distance), v.simulationDistance, rev, 5..32,
            { pluralStringResource(R.plurals.game_opt_chunks, it, it) }, { n -> edit { it.copy(simulationDistance = n) } }, on)
    }
    if (PresetKey.CLOUDS in has) item(key = "opt-clouds") {
        val kinds = if (ui.fastClouds) Clouds.entries else Clouds.entries.filter { it != Clouds.FAST }
        ChoiceRow(
            title = stringResource(R.string.game_opt_clouds),
            options = kinds.map { Choice(it, stringResource(cloudsName(it))) },
            selected = v.clouds,
            onSelect = { c -> edit { it.copy(clouds = c) } },
            enabled = on,
        )
    }
    if (PresetKey.PARTICLES in has) item(key = "opt-particles") {
        ChoiceRow(
            title = stringResource(R.string.game_opt_particles),
            options = PARTICLE_NAMES.mapIndexed { i, name -> Choice(i, stringResource(name)) },
            selected = v.particles.coerceIn(0, PARTICLE_NAMES.lastIndex),
            onSelect = { n -> edit { it.copy(particles = n) } },
            enabled = on,
        )
    }
    if (PresetKey.ENTITY_DISTANCE in has) item(key = "opt-entity-distance") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_entity_distance), (v.entityDistance * 100).roundToInt().coerceIn(50, 500), rev, 50..500,
            { stringResource(R.string.percent, it) }, { n -> edit { it.copy(entityDistance = n / 100.0) } }, on, step = 25)
    }
    if (PresetKey.BIOME_BLEND in has) item(key = "opt-biome-blend") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_biome_blend), v.biomeBlend, rev, 0..7,
            { if (it == 0) stringResource(R.string.game_opt_biome_blend_off) else it.toString() }, { n -> edit { it.copy(biomeBlend = n) } }, on)
    }
    if (PresetKey.MIPMAPS in has) item(key = "opt-mipmaps") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_mipmaps), v.mipmaps, rev, 0..4,
            { it.toString() }, { n -> edit { it.copy(mipmaps = n) } }, on)
    }
    if (PresetKey.SMOOTH_LIGHTING in has) item(key = "opt-smooth-lighting") {
        SegmentedSwitchRow(
            seg = Seg.Single,
            title = stringResource(R.string.game_opt_smooth_lighting),
            checked = v.smoothLighting,
            onCheckedChange = { b -> edit { it.copy(smoothLighting = b) } },
            enabled = on,
        )
    }
    if (PresetKey.ENTITY_SHADOWS in has) item(key = "opt-entity-shadows") {
        SegmentedSwitchRow(
            seg = Seg.Single,
            title = stringResource(R.string.game_opt_entity_shadows),
            checked = v.entityShadows,
            onCheckedChange = { b -> edit { it.copy(entityShadows = b) } },
            enabled = on,
        )
    }
    if (PresetKey.MAX_FPS in has) item(key = "opt-max-fps") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_max_fps), v.maxFps.coerceIn(10, UNLIMITED_FPS), rev, 10..UNLIMITED_FPS,
            { if (it >= UNLIMITED_FPS) stringResource(R.string.game_opt_max_fps_unlimited) else it.toString() }, { n -> edit { it.copy(maxFps = n) } }, on, step = 10)
    }
    if (PresetKey.VSYNC in has) item(key = "opt-vsync") {
        SegmentedSwitchRow(
            seg = Seg.Single,
            title = stringResource(R.string.game_opt_vsync),
            checked = v.vsync,
            onCheckedChange = { b -> edit { it.copy(vsync = b) } },
            enabled = on,
        )
    }
    if (PresetKey.CHUNK_UPDATES in has) item(key = "opt-chunk-updates") {
        ChoiceRow(
            title = stringResource(R.string.game_opt_chunk_updates),
            options = CHUNK_UPDATE_NAMES.mapIndexed { i, name -> Choice(i, stringResource(name)) },
            selected = v.chunkUpdates.coerceIn(0, CHUNK_UPDATE_NAMES.lastIndex),
            onSelect = { n -> edit { it.copy(chunkUpdates = n) } },
            enabled = on,
        )
    }
    item(key = "opt-resolution") {
        SliderRow(Seg.Single, stringResource(R.string.game_opt_resolution), ui.resolutionPercent.coerceIn(25, 100), rev, 25..100,
            { stringResource(R.string.percent, it) }, actions.onResolution, on, step = 5)
    }
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<Choice<T>>, selected: T, onSelect: (T) -> Unit, enabled: Boolean) {
    SegmentedBox(Seg.Single) {
        Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
        ConnectedChoice(options = options, selected = selected, onSelect = onSelect, enabled = enabled)
    }
}

private const val UNLIMITED_FPS = 260

private val PARTICLE_NAMES = listOf(R.string.game_opt_particles_all, R.string.game_opt_particles_decreased, R.string.game_opt_particles_minimal)
private val CHUNK_UPDATE_NAMES = listOf(R.string.game_opt_chunks_threaded, R.string.game_opt_chunks_semi, R.string.game_opt_chunks_full)

private fun cloudsName(c: Clouds) = when (c) {
    Clouds.OFF -> R.string.game_opt_clouds_off
    Clouds.FAST -> R.string.game_opt_clouds_fast
    Clouds.FANCY -> R.string.game_opt_clouds_fancy
}
