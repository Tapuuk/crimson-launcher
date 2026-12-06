package com.phonelauncher.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.text.text

/**
 * The "This phone" row, which opens a segment under it with what the launcher knows about the phone.
 * The segment sits between its row and the next one, so it is always a middle segment of the group.
 */
@Composable
fun PhoneRow(
    seg: Seg,
    phone: PhoneDetails,
    freeMemBytes: Long?,
    summary: String,
    leading: @Composable () -> Unit,
    onOpen: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "phoneChevron")
    val state = stringResource(if (open) R.string.settings_phone_expanded else R.string.settings_phone_collapsed)
    val action = stringResource(if (open) R.string.settings_phone_hide else R.string.settings_phone_show)
    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        SegmentedRow(
            seg = seg,
            title = stringResource(R.string.settings_this_phone),
            body = summary,
            leading = leading,
            trailing = { Icon(Icons.Filled.ExpandMore, null, Modifier.rotate(turn)) },
            modifier = Modifier.semantics {
                stateDescription = state
                onClick(label = action, action = null)
            },
            onClick = {
                open = !open
                if (open) onOpen()
            },
        )
        AnimatedVisibility(open, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            SegmentedBox(Seg(1, 3)) {
                PhoneDetailLines(phone, freeMemBytes)
            }
        }
    }
}

@Composable
private fun PhoneDetailLines(phone: PhoneDetails, freeMemBytes: Long?) {
    val lines = phoneLines(phone, freeMemBytes)
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.fillMaxWidth()) {
        lines.forEach { (label, value) ->
            Column {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
        }
        SecondaryButton(
            stringResource(R.string.settings_phone_copy),
            { clipboard.setText(AnnotatedString(lines.joinToString("\n") { (label, value) -> "$label: ${value.replace("\n", " ")}" })) },
            Modifier.align(Alignment.End),
        )
    }
}

/** Label and value of every line, in the order they show; lines with nothing to say are left out. */
@Composable
private fun phoneLines(phone: PhoneDetails, freeMemBytes: Long?): List<Pair<String, String>> {
    val res = LocalResources.current
    val d = phone.profile
    val out = ArrayList<Pair<String, String>>()
    out += res.getString(R.string.settings_phone_model) to "${d.manufacturer} ${d.model}"
    val maxKhz = d.cpuMaxFreqKhz.filterNotNull().maxOrNull()
    val cores = if (maxKhz != null) {
        res.getString(R.string.settings_phone_cores_ghz, d.cpuCores, "%.1f".format(maxKhz / 1_000_000.0))
    } else {
        res.getString(R.string.settings_phone_cores, d.cpuCores)
    }
    out += res.getString(R.string.settings_phone_chip) to "${d.socModel ?: d.hardware}, $cores"
    d.gpu?.let { gpu ->
        out += res.getString(R.string.settings_phone_gpu) to gpu.renderer
        out += res.getString(R.string.settings_phone_gles) to "${gpu.glesMajor}.${gpu.glesMinor}"
    }
    out += res.getString(R.string.settings_phone_vulkan) to (d.vulkan?.let { "${it.apiMajor}.${it.apiMinor}.${it.apiPatch}" } ?: res.getString(R.string.settings_phone_vulkan_none))
    d.vulkan?.driverVersion?.takeIf { it.isNotBlank() }?.let { out += res.getString(R.string.settings_phone_driver) to it }
    val total = res.megabytesText((d.totalMemBytes / 1_048_576).toInt())
    out += res.getString(R.string.settings_phone_memory) to
        if (freeMemBytes != null) res.getString(R.string.settings_phone_memory_free, total, res.megabytesText((freeMemBytes / 1_048_576).toInt())) else total
    out += res.getString(R.string.settings_phone_android) to res.getString(R.string.settings_phone_android_value, d.androidRelease, d.androidSdk)
    d.abis.firstOrNull()?.let {
        out += res.getString(R.string.settings_phone_abi) to
            res.getString(if (d.is64Bit) R.string.settings_phone_abi_64 else R.string.settings_phone_abi_32, it.androidName)
    }
    if (phone.pageSizeBytes > 0) out += res.getString(R.string.settings_phone_page) to res.getString(R.string.settings_phone_page_value, phone.pageSizeBytes / 1024)
    val w = d.screenShortSidePx
    val h = d.screenLongSidePx
    if (w != null && h != null) out += res.getString(R.string.settings_phone_screen) to "$w × $h"
    if (phone.renderer != null) {
        val reason = phone.rendererReason?.text()
        out += res.getString(R.string.settings_phone_graphics) to listOfNotNull(graphicsModeName(phone.renderer), reason).joinToString("\n")
    }
    return out
}
