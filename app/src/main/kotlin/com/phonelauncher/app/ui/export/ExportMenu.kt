package com.phonelauncher.app.ui.export

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.content.export.ExportFormat

@StringRes
fun ExportFormat.label(): Int = when (this) {
    ExportFormat.PRISM -> R.string.export_format_prism
    ExportFormat.MODRINTH -> R.string.export_format_modrinth
}

/** The items of the instance menu's Export submenu, in Prism's order. */
@Composable
fun exportMenuEntries(onExport: (ExportFormat) -> Unit): List<MenuEntry> =
    ExportFormat.entries.map { f -> MenuEntry(stringResource(f.label())) { onExport(f) } }
