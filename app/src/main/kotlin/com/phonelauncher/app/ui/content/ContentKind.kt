package com.phonelauncher.app.ui.content

import com.phonelauncher.core.model.ProjectType
import kotlinx.serialization.Serializable

/** The four content pages, the game-folder subfolder each one lists, and what its Download button browses. */
@Serializable
enum class ContentKind(val folder: String, val projectType: ProjectType) {
    MODS("mods", ProjectType.MOD),
    RESOURCE_PACKS("resourcepacks", ProjectType.RESOURCEPACK),
    SHADER_PACKS("shaderpacks", ProjectType.SHADER),

    /** Prism's global data packs folder, which a mod (Paxi, Open Loader, Global Packs) loads into every world. */
    DATA_PACKS("datapacks", ProjectType.DATAPACK),
}
