package com.phonelauncher.app.ui.instance.settings

import com.phonelauncher.core.model.JvmArgsText
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.ReservedEnv
import com.phonelauncher.engine.controls.SavedLayout
import kotlin.math.roundToInt
import com.phonelauncher.app.ui.components.focusRing

/** Java majors the app ships runtimes for. */
val JAVA_MAJORS = listOf(8, 17, 21, 25)

/** The runtime Auto picks: the smallest shipped one that is at least [required]. */
fun autoJava(required: Int): Int = JAVA_MAJORS.firstOrNull { it >= required } ?: JAVA_MAJORS.last()

private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

fun isEnvName(name: String) = ENV_NAME.matches(name)

/** A name the player may set: well formed and not one the engine sets itself. */
fun isAllowedEnvName(name: String) = isEnvName(name) && !ReservedEnv.contains(name)

/**
 * Picks a number on a slider. [value] null means the setting follows its default, shown as [inherited];
 * Use default stores null again.
 */
@Composable
fun SliderDialog(
    title: String,
    value: Int?,
    inherited: Int,
    range: IntRange,
    step: Int,
    label: @Composable (Int) -> String,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var local by rememberSaveable { mutableFloatStateOf((value ?: inherited).coerceIn(range).toFloat()) }
    val shown = (((local - range.first) / step).roundToInt() * step + range.first).coerceIn(range)
    BrickDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(label(shown), style = MaterialTheme.typography.displaySmallEmphasized, color = LauncherColors.accentText)
                LauncherSlider(
                    value = local,
                    onValueChange = { local = it },
                    onValueChangeFinished = { local = shown.toFloat() },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    name = title,
                    valueText = label(shown),
                )
                Row {
                    Text(label(range.first), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(label(range.last), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.save), { onSave(shown) }) },
        dismissButton = {
            Row {
                if (value != null) DialogButton(stringResource(R.string.use_default), { onSave(null) })
                DialogButton(stringResource(R.string.cancel), onDismiss)
            }
        },
    )
}

/** Java runtime choice: Auto, or one shipped major. Warns when the pick is older than the game needs. */
@Composable
fun JavaDialog(selected: Int?, required: Int, minecraftVersion: String, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    val options = listOf<Int?>(null) + JAVA_MAJORS
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.instance_java_runtime),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                    options.forEachIndexed { i, major ->
                        val label = if (major == null) {
                            stringResource(R.string.instance_java_auto, autoJava(required))
                        } else {
                            stringResource(R.string.instance_java_version, major)
                        }
                        SegmentedPickRow(
                            seg = Seg(i, options.size),
                            selected = selected == major,
                            onClick = { onPick(major) },
                            headline = { Text(label) },
                        )
                    }
                }
                if (selected != null && selected < required) {
                    Text(
                        stringResource(R.string.instance_java_too_old, minecraftVersion, required),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
    )
}

@Composable
fun accountName(account: Account): String =
    if (account.isOffline) stringResource(R.string.instance_play_as_offline, account.username) else account.username

/** Play as: the default account, or one of the signed-in ones. */
@Composable
fun AccountDialog(selected: String?, accounts: List<Account>, default: Account?, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    val count = accounts.size + 1
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.instance_play_as),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                SegmentedPickRow(
                    seg = Seg(0, count),
                    selected = selected == null,
                    onClick = { onPick(null) },
                    headline = {
                        Text(
                            default?.let { stringResource(R.string.instance_play_as_default_named, accountName(it)) }
                                ?: stringResource(R.string.instance_play_as_no_default),
                        )
                    },
                )
                accounts.forEachIndexed { i, account ->
                    SegmentedPickRow(
                        seg = Seg(i + 1, count),
                        selected = selected == account.id,
                        onClick = { onPick(account.id) },
                        headline = { Text(accountName(account)) },
                    )
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
    )
}

/** Which saved controls layout the game starts with; null is the default layout. */
@Composable
fun ControlsLayoutDialog(
    selected: String?,
    layouts: List<SavedLayout>,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
    onImport: () -> Unit = {},
    onShare: (String?) -> Unit = {},
    onSave: (String?) -> Unit = {},
) {
    val count = layouts.size + 1
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.instance_controls_layout),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                    SegmentedPickRow(
                        seg = Seg(0, count),
                        selected = selected == null,
                        onClick = { onPick(null) },
                        headline = { Text(stringResource(R.string.instance_controls_layout_default)) },
                    )
                    layouts.forEachIndexed { i, layout ->
                        SegmentedPickRow(
                            seg = Seg(i + 1, count),
                            selected = selected == layout.id,
                            onClick = { onPick(layout.id) },
                            headline = { Text(layout.name) },
                        )
                    }
                }
                if (layouts.isEmpty()) {
                    Text(
                        stringResource(R.string.instance_controls_layout_none),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
        dismissButton = {
            FlowRow {
                DialogButton(stringResource(R.string.instance_controls_layout_import), onImport)
                DialogButton(stringResource(R.string.instance_controls_layout_share), { onShare(selected) })
                DialogButton(stringResource(R.string.instance_controls_layout_save), { onSave(selected) })
            }
        },
    )
}

/** Puts [name]=[value] where [old] was, keeping the order; a null [old] adds it at the end. */
fun withEnv(env: Map<String, String>, old: String?, name: String, value: String): Map<String, String> {
    if (old == null || old !in env) return env + (name to value)
    val out = LinkedHashMap<String, String>()
    for ((k, v) in env) {
        if (k == old) out[name] = value else if (k != name) out[k] = v
    }
    return out
}

/** One row per variable: tap to edit, X to remove. A reserved name, from an import or an older save, is marked as ignored. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EnvEditor(env: Map<String, String>, onChange: (Map<String, String>) -> Unit, showTitle: Boolean = true) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var localEnv by remember { mutableStateOf(env) }
    LaunchedEffect(env) { localEnv = env }
    val commit = { next: Map<String, String> ->
        localEnv = next
        onChange(next)
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (showTitle) Text(stringResource(R.string.instance_env), style = MaterialTheme.typography.titleSmallEmphasized)
        localEnv.forEach { (name, value) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = Scale.Button).focusRing(MaterialTheme.shapes.small).clickable(onClickLabel = stringResource(R.string.instance_env_edit)) { editing = name },
            ) {
                Column(Modifier.weight(1f).padding(vertical = Space.xs)) {
                    Text(name, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall)
                    Text(value.ifEmpty { " " }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!isAllowedEnvName(name)) {
                        val why = if (isEnvName(name)) stringResource(R.string.instance_env_ignored, name) else stringResource(R.string.instance_env_name_invalid)
                        Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                IconAction(Icons.Filled.Close, stringResource(R.string.instance_env_remove, name), { commit(localEnv - name) }, place = IconPlace.Segment)
            }
        }
        SecondaryButton(stringResource(R.string.instance_env_add), { adding = true }, icon = Icons.Filled.Add)
    }
    if (adding) {
        EnvDialog(null, "", onSave = { n, v ->
            commit(withEnv(localEnv, null, n, v))
            adding = false
        }, onDismiss = { adding = false })
    }
    editing?.let { old ->
        EnvDialog(old, localEnv[old].orEmpty(), onSave = { n, v ->
            commit(withEnv(localEnv, old, n, v))
            editing = null
        }, onDismiss = { editing = null })
    }
}

@Composable
private fun EnvDialog(oldName: String?, oldValue: String, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(oldName.orEmpty()) }
    var value by rememberSaveable { mutableStateOf(oldValue) }
    val error = when {
        name.isEmpty() -> null
        !isEnvName(name) -> stringResource(R.string.instance_env_name_invalid)
        ReservedEnv.contains(name) -> stringResource(R.string.instance_env_name_reserved, name)
        else -> null
    }
    val action = stringResource(if (oldName == null) R.string.instance_env_add else R.string.save)
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (oldName == null) R.string.instance_env_add else R.string.instance_env_edit),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                BrickField(
                    value = name,
                    onValueChange = { name = it.trim() },
                    label = stringResource(R.string.instance_env_name),
                    isError = error != null,
                    supportingText = error,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                BrickField(
                    value = value,
                    onValueChange = { value = it },
                    label = stringResource(R.string.instance_env_value),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { DialogButton(action, { onSave(name, value) }, enabled = isAllowedEnvName(name)) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

/** Space-separated Java arguments; [onChange] gets the raw text on every keystroke. */
@Composable
fun JavaArgsField(initial: List<String>, label: String, hint: String, onChange: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(JvmArgsText.join(initial)) }
    BrickField(
        value = text,
        onValueChange = {
            text = it
            onChange(it)
        },
        label = label,
        supportingText = hint,
        singleLine = false,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        place = IconPlace.Segment,
        modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
    )
}

fun splitArgs(text: String): List<String> = JvmArgsText.split(text)
