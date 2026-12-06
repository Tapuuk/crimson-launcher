package com.phonelauncher.app.debug

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.app.ui.theme.SystemFonts
import com.phonelauncher.app.di.DemoFakes
import kotlin.system.exitProcess
import com.phonelauncher.app.ui.nav.AccountsRoute
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.nav.ContentRoute
import com.phonelauncher.app.ui.nav.BrowseRoute
import com.phonelauncher.app.ui.nav.CrashRoute
import com.phonelauncher.app.ui.nav.CreateInstanceRoute
import com.phonelauncher.app.ui.nav.DemoStarter
import com.phonelauncher.app.ui.nav.FirstRunRoute
import com.phonelauncher.app.ui.nav.HomeRoute
import com.phonelauncher.app.ui.nav.InstanceRoute
import com.phonelauncher.app.ui.nav.JavaRoute
import com.phonelauncher.app.ui.nav.LicensesRoute
import com.phonelauncher.app.ui.nav.ModDetailRoute
import com.phonelauncher.app.ui.nav.ModpackImportRoute
import com.phonelauncher.app.ui.nav.SessionDetailRoute
import com.phonelauncher.app.ui.nav.SessionsRoute
import com.phonelauncher.app.ui.nav.SettingsRoute
import com.phonelauncher.app.ui.nav.SignInRoute
import com.phonelauncher.app.ui.nav.SkinsRoute
import com.phonelauncher.app.ui.nav.ExportRoute
import com.phonelauncher.app.ui.nav.InstanceDefaultsRoute
import com.phonelauncher.app.ui.nav.InstanceVersionRoute
import com.phonelauncher.app.ui.nav.MinecraftLogRoute
import com.phonelauncher.app.ui.nav.ModpackPageRoute
import com.phonelauncher.app.ui.nav.NotesRoute
import com.phonelauncher.app.ui.nav.OtherLogsRoute
import com.phonelauncher.app.ui.nav.ScreenshotsRoute
import com.phonelauncher.app.ui.nav.ServersRoute
import com.phonelauncher.app.ui.nav.WorldsRoute
import com.phonelauncher.content.export.ExportFormat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import com.phonelauncher.app.fake.FakeAccountManager
import com.phonelauncher.app.ui.components.SkinTextures
import com.phonelauncher.core.model.SkinVariant
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.PhoneSafeStore
import com.phonelauncher.core.model.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * `am start ... --es screen <name> [--ez offline true] [--ez groups true] [--es theme system]` opens a screen
 * with demo data, so every screen can be captured from adb. `--ez demo false` goes back to the real modules.
 */
@Singleton
class DemoStart @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accounts: AccountManager,
    private val settings: SettingsRepository,
    private val sessions: SessionStore,
    private val paths: LauncherPaths,
    private val fakes: DemoFakes,
    private val skins: SkinTextures,
    private val instances: InstanceRepository,
    private val managedPacks: ManagedPacks,
    private val phoneSafe: PhoneSafeStore,
) : DemoStarter {
    private var modpack: File? = null

    override fun restartIfModeChanges(activity: Activity, intent: Intent): Boolean {
        val want = when {
            intent.hasExtra("demo") -> intent.getBooleanExtra("demo", false)
            intent.hasExtra("screen") -> true
            else -> return false
        }
        if (want == fakes.active) return false
        val marker = DemoMode.marker(activity)
        if (want) marker.createNewFile() else marker.delete()
        activity.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        exitProcess(0)
    }

    override fun takeModpack(): File? = modpack.also { modpack = null }

    override fun fontScale(intent: Intent): Float = intent.getFloatExtra("fontScale", 1f)

    override suspend fun stack(intent: Intent): List<Any>? {
        val screen = intent.getStringExtra("screen") ?: return null
        Log.i("DemoStart", "fonts ${SystemFonts.read(context.resources)}")
        val fake = accounts as? FakeAccountManager ?: return null
        val firstRun = screen == "firstrun"
        fake.seed(signedIn = !firstRun, offlineUnlocked = intent.getBooleanExtra("offline", false) || !firstRun)
        val follow = intent.getStringExtra("theme")?.let { it.equals("system", ignoreCase = true) }
        settings.update { it.copy(firstRunDone = !firstRun, followSystem = follow ?: it.followSystem) }
        if (intent.getBooleanExtra("groups", false)) seedGroups()
        val fabric = FakeData.FABRIC_ID
        if (intent.getBooleanExtra("phonesafe", false)) {
            val old = instances.get(FakeData.FORGE_OLD_ID)
            val mod = old?.let { FakeData.installedMods(it).firstOrNull { m -> !m.enabled } }
            if (mod != null) {
                phoneSafe.save(
                    PhoneSafeEntry(
                        FakeData.FORGE_OLD_ID, PhoneSafeKind.OFF, mod.fileName, System.currentTimeMillis(), fileName = mod.fileName,
                        name = "OptiFine", cause = PhoneSafeCause.CRASH, reasonCode = "crash_mod_needs_library",
                        reasonArgs = mapOf("mod" to "OptiFine", "lib" to "LWJGL"),
                        line = "java.lang.NoSuchMethodError: org.lwjgl.opengl.GL.createCapabilities", seen = true,
                    ),
                )
            }
        }
        val home = HomeRoute
        return when (screen) {
            "firstrun" -> listOf(FirstRunRoute)
            "home" -> listOf(home)
            "signin" -> listOf(home, SignInRoute(intent.getStringExtra("expiredFor")))
            "create" -> listOf(home, CreateInstanceRoute)
            "instance" -> listOf(home, InstanceRoute(fabric))
            "instance-old" -> listOf(home, InstanceRoute(FakeData.FORGE_OLD_ID))
            "instance-settings" -> listOf(home, InstanceRoute(fabric, tab = 1))
            "browse" -> listOf(home, InstanceRoute(fabric), BrowseRoute(fabric))
            "mods" -> listOf(home, InstanceRoute(fabric), ContentRoute(fabric, ContentKind.MODS))
            "resource-packs" -> listOf(home, InstanceRoute(fabric), ContentRoute(fabric, ContentKind.RESOURCE_PACKS))
            "shader-packs" -> listOf(home, InstanceRoute(fabric), ContentRoute(fabric, ContentKind.SHADER_PACKS))
            "data-packs" -> listOf(home, InstanceRoute(fabric), ContentRoute(fabric, ContentKind.DATA_PACKS))
            "mod" -> listOf(home, InstanceRoute(fabric), BrowseRoute(fabric), ModDetailRoute(fabric, "YL57xq9U"))
            "modpack" -> listOf(home, ModpackImportRoute())
            "modpack-review" -> {
                modpack = withContext(Dispatchers.IO) {
                    paths.cacheDir.resolve("demo").apply { mkdirs() }.resolve("Better Adventures.mrpack").apply { writeBytes(ByteArray(0)) }
                }
                listOf(home, ModpackImportRoute())
            }
            "modpack-update" -> {
                val hardcore = instances.create("Big Forge pack (hardcore)", "1.19.2", Loader.FORGE, "43.4.0", "modrinth:big-forge-pack")
                    .copy(installed = true).also { instances.update(it) }
                listOf(FakeData.FORGE_PACK_ID to "2.3.0", hardcore.id to "2.1.0").forEach { (id, version) ->
                    managedPacks.save(id, ManagedPack(ModSource.MODRINTH, "Big Forge pack", version, "big-forge-pack", "v$version"))
                }
                modpack = withContext(Dispatchers.IO) {
                    paths.cacheDir.resolve("demo").apply { mkdirs() }.resolve("Big Forge pack.mrpack").apply { writeBytes(ByteArray(0)) }
                }
                listOf(home, ModpackImportRoute())
            }
            "crash" -> {
                val dir = sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
                listOf(home, CrashRoute(FakeData.FORGE_PACK_ID, dir))
            }
            "sessions" -> listOf(home, SessionsRoute(fabric))
            "session" -> {
                val dir = sessions.sessions(fabric).first().maxBy { it.startedAtEpochMs }.dirPath
                listOf(home, SessionsRoute(fabric), SessionDetailRoute(fabric, dir))
            }
            "settings" -> listOf(home, SettingsRoute)
            "accounts" -> {
                val alex = fake.createOffline("Alex_Offline")
                fake.setActive(if (intent.getBooleanExtra("offlineDefault", false)) alex.id else fake.accounts.first().first().id)
                if (intent.getBooleanExtra("lockOffline", false)) fake.lockOffline()
                listOf(home, SettingsRoute, AccountsRoute)
            }
            "skins" -> {
                val id = fake.active.value!!.id
                fake.demoSkin(id, STEVE, SkinVariant.CLASSIC)
                runCatching { skins.library.add(skins.bytes(ALEX), SkinVariant.SLIM) }
                listOf(home, SettingsRoute, AccountsRoute, SkinsRoute(id))
            }
            "skins-offline" -> {
                val offline = fake.createOffline("Alex_Offline")
                runCatching { skins.library.setOffline(offline.id, skins.library.add(skins.bytes(ALEX), SkinVariant.SLIM).id) }
                listOf(home, SettingsRoute, AccountsRoute, SkinsRoute(offline.id))
            }
            "java" -> listOf(home, SettingsRoute, JavaRoute)
            "licenses" -> listOf(home, SettingsRoute, LicensesRoute)
            "worlds" -> listOf(home, InstanceRoute(fabric), WorldsRoute(fabric))
            "servers" -> listOf(home, InstanceRoute(fabric), ServersRoute(fabric))
            "screenshots" -> listOf(home, InstanceRoute(fabric), ScreenshotsRoute(fabric))
            "notes" -> listOf(home, InstanceRoute(fabric), NotesRoute(fabric))
            "mclog" -> listOf(home, InstanceRoute(fabric), MinecraftLogRoute(fabric))
            "mclog-crash" -> {
                val dir = sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
                withContext(Dispatchers.IO) { File(dir).apply { mkdirs() }.resolve("latestlog.txt").writeText(DEMO_GAME_LOG) }
                listOf(home, InstanceRoute(FakeData.FORGE_PACK_ID), MinecraftLogRoute(FakeData.FORGE_PACK_ID, dir))
            }
            "other-logs" -> listOf(home, InstanceRoute(fabric), OtherLogsRoute(fabric))
            "export" -> listOf(home, InstanceRoute(fabric), ExportRoute(fabric, ExportFormat.MODRINTH))
            "modpack-page" -> listOf(home, InstanceRoute(FakeData.FORGE_PACK_ID), ModpackPageRoute(FakeData.FORGE_PACK_ID))
            "version" -> listOf(home, InstanceRoute(fabric), InstanceVersionRoute(fabric))
            "instance-defaults" -> listOf(home, SettingsRoute, InstanceDefaultsRoute)
            else -> listOf(home)
        }
    }

    /** Seven instances, so Home shows search, sorted into two groups with one left ungrouped. */
    private suspend fun seedGroups() {
        if (instances.instances().first().size > 3) return
        listOf(
            Triple("Create: Above and Beyond", "1.20.1", "Modded"),
            Triple("All the Mods 9", "1.20.1", "Modded"),
            Triple("Hardcore world", "1.21.4", "Survival"),
            Triple("Snapshot test", "1.21.5", null),
        ).forEach { (name, version, group) ->
            val i = instances.create(name, version, if (group == "Modded") Loader.FORGE else Loader.VANILLA, null, null)
            instances.update(i.copy(settings = i.settings.copy(group = group)))
        }
        mapOf(FakeData.FORGE_PACK_ID to "Modded", FakeData.FABRIC_ID to "Survival").forEach { (id, group) ->
            instances.get(id)?.let { instances.update(it.copy(settings = it.settings.copy(group = group))) }
        }
    }
}


private val DEMO_GAME_LOG = """
[17:04:01] [main/INFO]: Loading Minecraft 1.20.1 with Forge 47.3.0
[17:04:02] [main/INFO]: Found mod file embeddium-0.3.31+mc1.20.1.jar of type MOD with provider net.minecraftforge.fml.loading.moddiscovery.ModFileParser
[17:04:03] [main/WARN]: Mod file /data/user/0/com.phonelauncher/files/launcher/instances/big-forge-pack/minecraft/mods/oculus-mc1.20.1-1.7.0.jar is missing mods.toml metadata
[17:04:05] [modloading-worker-0/INFO]: Registered 412 blocks and 1034 items
""".trimIndent() + (1..70).joinToString("\n", prefix = "\n") { "[17:04:06] [modloading-worker-${it % 4}/INFO]: Registered recipe type minecraft:crafting_$it with 3 ingredients" } + "\n" + """
[17:04:07] [Render thread/WARN]: Shader compile failed for program 'terrain_solid': 0:12(5): error: could not find a matching function
[17:04:08] [Render thread/ERROR]: Failed to load resource pack file/Faithful 32x - 1.20.1.zip
java.io.IOException: Invalid zip file: central directory is missing at offset 4821133
    at net.minecraft.server.packs.FilePackResources.m_8017_(FilePackResources.java:58)
    at net.minecraft.client.resources.ClientPackSource.m_245521_(ClientPackSource.java:91)
    at net.minecraft.client.Minecraft.<init>(Minecraft.java:512)
Caused by: java.util.zip.ZipException: zip END header not found
    ... 3 more
[17:04:09] [Render thread/INFO]: OpenGL 4.6 (Core Profile) Mesa MobileGlues 1.2.0
[17:04:11] [Render thread/FATAL]: Reported exception thrown!
net.minecraft.ReportedException: Rendering overlay
    at net.minecraft.client.renderer.GameRenderer.m_109093_(GameRenderer.java:1050)
[17:04:11] [Render thread/INFO]: Stopping!
""".trimIndent()

/** Mojang's own Steve and Alex skins. */
private const val STEVE = "http://textures.minecraft.net/texture/1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b"
private const val ALEX = "http://textures.minecraft.net/texture/3b60a1f6d562f52aaebbf1434f1de147933a3affe0e764fa49ea057536623cd3"

@Module
@InstallIn(SingletonComponent::class)
interface DemoStartModule {
    @Binds
    fun demoStarter(impl: DemoStart): DemoStarter
}
