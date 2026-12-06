package com.phonelauncher.app.ui.nav

import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.content.export.ExportFormat
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.serialization.Serializable

@Serializable data object FirstRunRoute
/** [expiredFor]: the account whose sign-in ran out, when Play opened this page. */
@Serializable data class SignInRoute(val expiredFor: String? = null)
@Serializable data object HomeRoute
@Serializable data object CreateInstanceRoute
@Serializable data class InstanceRoute(val instanceId: String, val tab: Int = 0)
/** Download content of [type] into the instance; modpacks have no instance and browse only [source]. */
@Serializable data class BrowseRoute(val instanceId: String?, val type: ProjectType = ProjectType.MOD, val source: ModSource? = null)
@Serializable data class ContentRoute(val instanceId: String, val kind: ContentKind, val onlyWarnings: Boolean = false)
@Serializable data class ModDetailRoute(
    val instanceId: String,
    val projectId: String,
    val source: ModSource = ModSource.MODRINTH,
    val type: ProjectType? = null,
)
@Serializable data class ModpackRoute(val projectId: String, val source: ModSource)
/** [incomingFile] is a pack another app opened, already copied into the incoming folder. */
@Serializable data class ModpackImportRoute(val incomingFile: String? = null)
@Serializable data class ExportRoute(val instanceId: String, val format: ExportFormat)
@Serializable data class ModpackPageRoute(val instanceId: String)
@Serializable data class CrashRoute(val instanceId: String, val sessionDir: String)
@Serializable data class SessionsRoute(val instanceId: String)
@Serializable data class SessionDetailRoute(val instanceId: String, val sessionDir: String)
@Serializable data class WorldsRoute(val instanceId: String)
@Serializable data class ServersRoute(val instanceId: String)
@Serializable data class ScreenshotsRoute(val instanceId: String)
@Serializable data class NotesRoute(val instanceId: String)
/** [sessionDir] pins the Minecraft log to one session; without it the log follows the newest one. */
@Serializable data class MinecraftLogRoute(val instanceId: String, val sessionDir: String? = null)
@Serializable data class OtherLogsRoute(val instanceId: String)
/** [path] is relative to the instance's game folder, inside logs/ or crash-reports/. */
@Serializable data class LogFileRoute(val instanceId: String, val path: String)
@Serializable data object SettingsRoute
/** Controller settings; with [instanceId], that instance's, which can turn on its own copy. */
@Serializable data class ControllerRoute(val instanceId: String? = null)
@Serializable data object LicensesRoute
@Serializable data object LauncherLogRoute
@Serializable data object AccountsRoute
@Serializable data class SkinsRoute(val accountId: String)
@Serializable data object JavaRoute
@Serializable data class InstanceVersionRoute(val instanceId: String)
@Serializable data object InstanceDefaultsRoute
