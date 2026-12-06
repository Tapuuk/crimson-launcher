package com.phonelauncher.app.ui.icons

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.phonelauncher.app.R

/** Built-in pixel-art instance icon backed by a raw texture drawable. */
class PixelIcon(
    val key: String,
    @StringRes val label: Int,
    @DrawableRes val drawable: Int,
    val isItem: Boolean = false,
)

object PixelIcons {
    val all: List<PixelIcon> = listOf(
        PixelIcon("grass", R.string.icon_grass, R.drawable.mc_icon_grass),
        PixelIcon("dirt", R.string.icon_dirt, R.drawable.mc_icon_dirt),
        PixelIcon("stone", R.string.icon_stone, R.drawable.mc_icon_stone),
        PixelIcon("sand", R.string.icon_sand, R.drawable.mc_icon_sand),
        PixelIcon("snow", R.string.icon_snow, R.drawable.mc_icon_snow),
        PixelIcon("leaves", R.string.icon_leaves, R.drawable.mc_icon_leaves),
        PixelIcon("log", R.string.icon_log, R.drawable.mc_icon_log),
        PixelIcon("planks", R.string.icon_planks, R.drawable.mc_icon_planks),
        PixelIcon("bricks", R.string.icon_bricks, R.drawable.mc_icon_bricks),
        PixelIcon("netherrack", R.string.icon_netherrack, R.drawable.mc_icon_netherrack),
        PixelIcon("obsidian", R.string.icon_obsidian, R.drawable.mc_icon_obsidian),
        PixelIcon("tnt", R.string.icon_tnt, R.drawable.mc_icon_tnt),
        PixelIcon("diamond_ore", R.string.icon_diamond_ore, R.drawable.mc_icon_diamond_ore),
        PixelIcon("gold_ore", R.string.icon_gold_ore, R.drawable.mc_icon_gold_ore),
        PixelIcon("iron_ore", R.string.icon_iron_ore, R.drawable.mc_icon_iron_ore),
        PixelIcon("emerald_ore", R.string.icon_emerald_ore, R.drawable.mc_icon_emerald_ore),
        PixelIcon("diamond", R.string.icon_diamond, R.drawable.mc_icon_diamond, isItem = true),
        PixelIcon("gold", R.string.icon_gold, R.drawable.mc_icon_gold, isItem = true),
        PixelIcon("iron", R.string.icon_iron, R.drawable.mc_icon_iron, isItem = true),
        PixelIcon("heart", R.string.icon_heart, R.drawable.mc_icon_heart, isItem = true),
    )

    fun byKey(key: String): PixelIcon? = all.firstOrNull { it.key == key }
}
