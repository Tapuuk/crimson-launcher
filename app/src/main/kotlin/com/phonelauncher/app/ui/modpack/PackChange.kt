package com.phonelauncher.app.ui.modpack

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersion

/** Warnings for a pack update that moves an instance to another Minecraft version or loader. */
@Composable
fun packChangeWarnings(fromMinecraft: String, fromLoader: Loader, toMinecraft: String, toLoader: Loader): List<String> = buildList {
    if (fromMinecraft != toMinecraft) {
        add(stringResource(R.string.pack_update_minecraft, fromMinecraft, toMinecraft))
        val from = MinecraftVersion.parseOrNull(fromMinecraft)
        val to = MinecraftVersion.parseOrNull(toMinecraft)
        if (from != null && to != null && to < from) add(stringResource(R.string.version_confirm_downgrade))
    }
    if (fromLoader != toLoader) add(stringResource(R.string.pack_update_loader, loaderName(fromLoader), loaderName(toLoader)))
}
