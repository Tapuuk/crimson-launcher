package com.phonelauncher.app.ui.text

import android.content.res.Resources
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.KillCause
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId

fun Resources.graphicsModeName(id: RendererId?): String = when (id) {
    null -> getString(R.string.graphics_mode_next)
    RendererId.MOBILEGLUES -> getString(R.string.graphics_mode_mobileglues)
    RendererId.GL4ES -> getString(R.string.graphics_mode_gl4es)
    RendererId.ZINK -> getString(R.string.graphics_mode_zink)
    RendererId.ANGLE -> getString(R.string.graphics_mode_angle)
    RendererId.LTW -> getString(R.string.graphics_mode_ltw)
    RendererId.NATIVE_VULKAN -> getString(R.string.graphics_mode_native_vulkan)
    else -> id.id
}

fun Resources.graphicsApiName(api: GraphicsApi): String = when (api) {
    GraphicsApi.OPENGL -> getString(R.string.graphics_api_opengl)
    GraphicsApi.VULKAN -> getString(R.string.graphics_api_vulkan)
}

@Composable
@ReadOnlyComposable
fun graphicsModeName(id: RendererId?): String = LocalResources.current.graphicsModeName(id)

@Composable
@ReadOnlyComposable
fun graphicsApiName(api: GraphicsApi): String = LocalResources.current.graphicsApiName(api)

@Composable
@ReadOnlyComposable
fun loaderName(loader: Loader): String = stringResource(
    when (loader) {
        Loader.VANILLA -> R.string.loader_vanilla
        Loader.FABRIC -> R.string.loader_fabric
        Loader.QUILT -> R.string.loader_quilt
        Loader.FORGE -> R.string.loader_forge
        Loader.NEOFORGE -> R.string.loader_neoforge
    },
)

@Composable
@ReadOnlyComposable
fun levelLabel(level: Level): String = stringResource(
    when (level) {
        Level.WORKS -> R.string.level_works
        Level.RISKY -> R.string.level_risky
        Level.BROKEN -> R.string.level_broken
        Level.UNKNOWN -> R.string.level_unknown
    },
)

fun levelIcon(level: Level): ImageVector = when (level) {
    Level.WORKS -> Icons.Filled.CheckCircle
    Level.RISKY -> Icons.Filled.Warning
    Level.BROKEN -> Icons.Filled.Cancel
    Level.UNKNOWN -> Icons.AutoMirrored.Filled.HelpOutline
}

@Composable
@ReadOnlyComposable
fun exitLabel(exit: ExitInfo?): String =
    if (exit?.reason == ExitReason.KILLED_BY_SYSTEM) {
        stringResource(
            when (exit.killCause) {
                KillCause.LOW_MEMORY -> R.string.exit_killed
                KillCause.USER -> R.string.exit_user_stopped
                KillCause.UNKNOWN -> R.string.exit_unknown
            },
        )
    } else {
        exitLabel(exit?.reason)
    }

@Composable @ReadOnlyComposable
fun exitLabel(reason: ExitReason?): String = stringResource(
    when (reason) {
        null -> R.string.exit_running
        ExitReason.NORMAL -> R.string.exit_normal
        ExitReason.USER_STOPPED -> R.string.exit_user_stopped
        ExitReason.JAVA_CRASH, ExitReason.NATIVE_CRASH -> R.string.exit_crash
        ExitReason.KILLED_BY_SYSTEM -> R.string.exit_killed
        ExitReason.LAUNCH_FAILED -> R.string.exit_launch_failed
        ExitReason.NO_FIRST_FRAME -> R.string.exit_no_first_frame
        ExitReason.HUNG -> R.string.exit_hung
    },
)

/** [modName] turns a file name into the mod's name, and [installName] names a mod to install, where the caller knows them. */
fun Resources.fixLabel(fix: Fix, installName: (Fix.InstallMod) -> String = { it.name }, modName: (String) -> String = { it }): String = when (fix) {
    is Fix.InstallMod -> getString(R.string.fix_install_mod, installName(fix))
    is Fix.UpdateMod -> getString(R.string.fix_update_mod, modName(fix.fileName))
    is Fix.DisableMods ->
        if (fix.fileNames.size == 1) getString(R.string.fix_disable_one, modName(fix.fileNames.first()))
        else getString(R.string.fix_disable_many, fix.fileNames.size)
    is Fix.SwitchRenderer -> getString(R.string.fix_switch_mode, graphicsModeName(fix.to))
    is Fix.SwitchGraphicsApi -> getString(R.string.fix_switch_api, graphicsApiName(fix.to))
    is Fix.SetHeap -> getString(R.string.fix_set_heap, megabytesText(fix.heapMb))
    is Fix.SetRenderDistance -> getString(R.string.fix_render_distance, fix.chunks)
    is Fix.SwitchRuntime -> getString(R.string.fix_switch_runtime, fix.javaMajorVersion)
    Fix.DisableShaders -> getString(R.string.fix_disable_shaders)
    is Fix.DisableResourcePack -> getString(R.string.fix_disable_resource_pack, fix.pack)
    is Fix.DisableDataPack -> getString(R.string.fix_disable_data_pack, fix.pack)
    is Fix.ResetConfigFile -> getString(R.string.fix_reset_config, fix.path.substringAfterLast('/'))
    is Fix.ResetGameOption -> getString(R.string.fix_reset_option, fix.key)
    Fix.SafeMode -> getString(R.string.fix_safe_mode)
    is Fix.Advice -> CodeText.resolve(this, fix.code, emptyMap(), fix.fallbackText)
    Fix.ShareSession -> getString(R.string.fix_share)
}

fun Resources.fixDoneLabel(fix: Fix, modName: (String) -> String = { it }): String = when (fix) {
    is Fix.DisableMods ->
        if (fix.fileNames.size == 1) getString(R.string.fix_done_disable_one, modName(fix.fileNames.first()))
        else getString(R.string.fix_done_disable_many, fix.fileNames.size)
    is Fix.SwitchRenderer -> getString(R.string.fix_done_mode, graphicsModeName(fix.to))
    is Fix.SwitchGraphicsApi -> getString(R.string.fix_done_api, graphicsApiName(fix.to))
    is Fix.SetHeap -> getString(R.string.fix_done_heap, megabytesText(fix.heapMb))
    Fix.DisableShaders -> getString(R.string.fix_done_shaders)
    is Fix.SwitchRuntime -> getString(R.string.fix_done_runtime, fix.javaMajorVersion)
    is Fix.DisableResourcePack -> getString(R.string.fix_done_resource_pack, fix.pack)
    is Fix.DisableDataPack -> getString(R.string.fix_done_data_pack, fix.pack)
    is Fix.ResetConfigFile -> getString(R.string.fix_done_config, fix.path.substringAfterLast('/'))
    is Fix.ResetGameOption -> getString(R.string.fix_done_option, fix.key)
    else -> getString(R.string.fix_done_generic)
}

@Composable
@ReadOnlyComposable
fun fixLabel(fix: Fix, installName: (Fix.InstallMod) -> String = { it.name }, modName: (String) -> String = { it }): String =
    LocalResources.current.fixLabel(fix, installName, modName)

@Composable
@ReadOnlyComposable
fun fixDoneLabel(fix: Fix, modName: (String) -> String = { it }): String = LocalResources.current.fixDoneLabel(fix, modName)

fun Fix.isApplicable(): Boolean = this !is Fix.Advice && this !is Fix.ShareSession

@Composable
fun formatBytes(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, bytes)

/** "1.21.1 · Fabric 0.16.9"; a vanilla instance named after its version says just "Vanilla", since the name already holds the version. */
@Composable
@ReadOnlyComposable
fun instanceSubtitle(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?): String = when {
    loader == Loader.VANILLA && name.trim() == minecraftVersion -> loaderName(loader)
    else -> stringResource(R.string.instance_subtitle, minecraftVersion, listOfNotNull(loaderName(loader), loaderVersion).joinToString(" "))
}
