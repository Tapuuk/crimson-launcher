package com.phonelauncher.app.ui.content

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R

@Composable
fun ContentKind.title(): String = stringResource(
    when (this) {
        ContentKind.MODS -> R.string.content_mods
        ContentKind.RESOURCE_PACKS -> R.string.content_resource_packs
        ContentKind.SHADER_PACKS -> R.string.content_shader_packs
        ContentKind.DATA_PACKS -> R.string.content_data_packs
    },
)
