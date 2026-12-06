package com.phonelauncher.engine.launch

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.MinecraftVersion
import com.phonelauncher.core.model.PlayerSkin
import com.phonelauncher.core.model.WeeklySnapshot
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.ServerAddress
import com.phonelauncher.engine.renderer.EngineRenderer
import java.io.File

/** Where the engine's own files live for one launch. All paths are absolute. */
data class EngineDirs(
    val runtimeHome: File,
    val runtimeMajor: Int,
    val nativeLibDir: File,
    val lwjglNativesDir: File,
    /** Unpacked engine assets: lwjgl3/, caciocavallo/, caciocavallo17/, MioLibPatcher/, security/, forge_installer/. */
    val componentsDir: File,
    /** `user.home`; holds `.minecraft` pointing at the launcher root. */
    val homeDir: File,
    val gameDir: File,
    val libraryDir: File,
    val cacheDir: File,
    val sessionDir: File,
    val resolvConf: File,
    /** Where the JVM writes hs_err files: the launch channel, outside the shareable session folder. */
    val errorDir: File,
    val abi: Abi = Abi.ARM64_V8A,
)

data class HostFacts(
    val osRelease: String,
    val timezone: String,
    val language: String,
    val processors: Int,
    val launcherName: String,
    val launcherVersion: String,
)

/** Values only the game process knows; [LaunchArgs] leaves these placeholders in the argument list. */
object RuntimePlaceholders {
    /** Stays in the argument list; the boot class swaps in the token it reads from [TOKEN_FD]'s pipe. */
    const val ACCESS_TOKEN = "\${pl_access_token}"
    const val TOKEN_FD = "\${pl_token_fd}"
    const val WINDOW_WIDTH = "\${pl_window_width}"
    const val WINDOW_HEIGHT = "\${pl_window_height}"

    fun fill(arg: String, values: Map<String, String>): String {
        var out = arg
        for ((k, v) in values) out = out.replace(k, v)
        return out
    }
}

enum class LwjglVersion(val dir: String) { V3_3_3("3.3.3"), V3_4_3("3.4.3") }

/** [requested] is the LWJGL 3 version the game's version.json names, when it names one. */
data class LwjglPick(val version: LwjglVersion, val isLwjgl2: Boolean, val requested: MinecraftVersion? = null) {
    val differsFromRequested: Boolean
        get() = !isLwjgl2 && requested != null && MinecraftVersion(version.dir.split('.').map(String::toInt), null).compareTo(requested) != 0

    /**
     * LWJGL 3 games read input through GLFW callbacks and make GL calls inside them (1.13's world list screen asks for
     * the thread's GL capabilities in its click handler), so the callbacks must run on the polling thread. LWJGL 2
     * games go through lwjglx, whose callbacks only fill input buffers.
     */
    val queuesInput: Boolean get() = !isLwjgl2
}

/** Builds the JVM command line the engine's launcher passes to VMLauncher.launchJVM, argv[0] included. */
object LaunchArgs {
    /** Arguments a user or auto-setup may not set, because the engine sets them itself. */
    val PROTECTED_PREFIXES = listOf(
        "-Xms", "-Xmx", "-d32", "-d64", "-Xint",
        "-XX:+UseTransparentHugePages", "-XX:+UseLargePagesInMetaspace", "-XX:+UseLargePages",
        "-Dorg.lwjgl.opengl.libname", "-Dorg.lwjgl.freetype.libname", "-XX:ActiveProcessorCount",
        "-Dpl.tokenFd", "-Dpl.threadDump", "-XX:ErrorFile", "-Dpl.legacySkins",
    )

    /** Main class of components/plboot/plboot.jar (engine/src/boot/java). */
    const val BOOT_MAIN = "com.phonelauncher.boot.Boot"

    /** Forge 1.17 to 1.17.1 ships it as a module that does not export its package to Boot, which calls its main by reflection. */
    private const val BOOTSTRAP_LAUNCHER = "cpw.mods.bootstraplauncher.BootstrapLauncher"

    /** A 32-bit JVM can't map a larger heap next to the game's native memory. */
    const val MAX_HEAP_MB_32BIT = 696

    /** Sodium's switch for its LWJGL version check (CaffeineMC/sodium#2561). */
    const val SODIUM_LWJGL_CHECK = "sodium.checks.issue2561"

    fun bootJar(componentsDir: File) = File(componentsDir, "plboot/plboot.jar")

    /** The library LWJGL opens as OpenGL (`-Dorg.lwjgl.opengl.libname`). */
    fun lwjglGlLibrary(renderer: EngineRenderer): String = if (renderer.useSfpew) "libSimpleFPEWrapper.so" else renderer.glLibrary

    fun pickLwjgl(profile: LaunchProfile): LwjglPick {
        val coord = profile.skippedLibraries.firstOrNull {
            it.startsWith("org.lwjgl:lwjgl:") || it.startsWith("org.lwjgl.lwjgl:lwjgl:")
        }
        // Entries read "group:name:version[:classifier] (reason)".
        val version = coord?.substringBefore(' ')?.split(':')?.getOrNull(2)?.let { MinecraftVersion.parseOrNull(it.substringBefore('-')) }
            ?: return LwjglPick(LwjglVersion.V3_3_3, isLwjgl2 = false)
        val isLwjgl2 = version.parts.first() < 3
        // 3.4 dropped methods that games before 26.1 call, such as mallocStack, so they keep 3.3.3. Sodium refuses any
        // LWJGL but the one its Minecraft version ships, which [SODIUM_LWJGL_CHECK] turns off.
        val pick = when {
            isLwjgl2 -> LwjglVersion.V3_3_3
            version >= MinecraftVersion(listOf(3, 4), null) -> LwjglVersion.V3_4_3
            else -> LwjglVersion.V3_3_3
        }
        return LwjglPick(pick, isLwjgl2, version.takeUnless { isLwjgl2 })
    }

    /** The engine's LWJGL jars, put ahead of the profile classpath (lwjglx last, for LWJGL 2 games). */
    fun lwjglClasspath(lwjglDir: File, pick: LwjglPick): Pair<List<String>, List<String>> {
        val jars = lwjglDir.listFiles { f -> f.isFile && f.name.endsWith(".jar") }.orEmpty().sortedBy { it.name }
        val first = listOf("lwjgl.jar", "lwjgl-${pick.version.dir}-merged-modules.jar")
        val head = first.mapNotNull { n -> jars.firstOrNull { it.name == n } } +
            jars.filter { it.name !in first && it.name != "lwjgl-lwjglx.jar" }
        val tail = if (pick.isLwjgl2) jars.filter { it.name == "lwjgl-lwjglx.jar" } else emptyList()
        return head.map { it.absolutePath } to tail.map { it.absolutePath }
    }

    /** "msa" from 1.19.3 (22w43a added chat signing), else "mojang"; ids that don't parse are treated as new. */
    fun userType(minecraftVersion: String): String {
        val v = MinecraftVersion.parseOrNull(minecraftVersion) ?: return "msa"
        return if (v >= MinecraftVersion(listOf(1, 19, 3), null)) "msa" else "mojang"
    }

    fun cacioArgs(componentsDir: File, isJava8: Boolean): List<String> {
        val args = mutableListOf(
            "-Djava.awt.headless=false",
            "-Dcacio.managed.screensize=$AWT_WIDTH" + "x" + "$AWT_HEIGHT",
            "-Dcacio.font.fontmanager=sun.awt.X11FontManager",
            "-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler",
            "-Dswing.defaultlaf=javax.swing.plaf.metal.MetalLookAndFeel",
        )
        val cacioDir = File(componentsDir, if (isJava8) "caciocavallo" else "caciocavallo17")
        val jars = cacioDir.listFiles { f -> f.name.endsWith(".jar") }.orEmpty().sortedBy { it.name }
        if (isJava8) {
            args += "-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit"
            args += "-Djava.awt.graphicsenv=net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment"
        } else {
            val tta = jars.firstOrNull { it.name.contains("cacio-tta") }
                ?: throw IllegalStateException("Caciocavallo jars are missing from $cacioDir")
            args += "-javaagent:${tta.absolutePath}"
            args += "-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit"
            args += "-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment"
            listOf(
                "java.desktop/java.awt", "java.desktop/java.awt.peer", "java.desktop/sun.awt.image",
                "java.desktop/sun.java2d", "java.desktop/java.awt.dnd.peer", "java.desktop/sun.awt",
                "java.desktop/sun.awt.event", "java.desktop/sun.awt.datatransfer", "java.desktop/sun.font",
                "java.base/sun.security.action",
            ).forEach { args += "--add-exports=$it=ALL-UNNAMED" }
            listOf(
                "java.base/java.util", "java.desktop/java.awt", "java.desktop/sun.font",
                "java.desktop/sun.java2d", "java.base/java.lang.reflect", "java.base/java.net",
            ).forEach { args += "--add-opens=$it=ALL-UNNAMED" }
        }
        args += "-Xbootclasspath/" + (if (isJava8) "p" else "a") + jars.joinToString("") { ":" + it.absolutePath }
        return args
    }

    /** The engine's defaults, each skipped when [userArgs] already sets the same property. */
    fun overridableDefaults(dirs: EngineDirs, host: HostFacts): List<String> = listOf(
        "-Djava.home=${dirs.runtimeHome.absolutePath}",
        "-Djava.io.tmpdir=${dirs.cacheDir.absolutePath}",
        "-Djna.boot.library.path=${dirs.nativeLibDir.absolutePath}",
        "-Duser.home=${dirs.homeDir.absolutePath}",
        "-Duser.language=${host.language}",
        "-Dos.name=Linux",
        "-Dos.version=Android-${host.osRelease}",
        "-Dpojav.path.minecraft=${dirs.gameDir.absolutePath}",
        "-Duser.timezone=${host.timezone}",
        "-Dorg.lwjgl.vulkan.libname=libvulkan.so",
        "-Dglfwstub.windowWidth=${RuntimePlaceholders.WINDOW_WIDTH}",
        "-Dglfwstub.windowHeight=${RuntimePlaceholders.WINDOW_HEIGHT}",
        "-Dglfwstub.initEgl=false",
        "-Dext.net.resolvPath=${dirs.resolvConf.absolutePath}",
        "-Dlog4j2.formatMsgNoLookups=true",
        "-Dnet.minecraft.clientmodname=${host.launcherName}",
        "-Dfml.earlyprogresswindow=false",
        "-Dloader.disable_forked_guis=true",
        "-Djdk.lang.Process.launchMechanism=FORK",
    )

    fun build(
        profile: LaunchProfile,
        account: Account,
        config: LaunchConfig,
        renderer: EngineRenderer,
        dirs: EngineDirs,
        host: HostFacts,
        sessionJvmArgs: List<String>,
        quickPlay: QuickPlay? = null,
    ): List<String> {
        val pick = pickLwjgl(profile)
        val lwjglDir = File(dirs.componentsDir, "lwjgl3/${pick.version.dir}")
        val (lwjglHead, lwjglTail) = lwjglClasspath(lwjglDir, pick)
        val classpath = (lwjglHead + profile.classpath + lwjglTail + bootJar(dirs.componentsDir).absolutePath).joinToString(":")

        val userArgs = config.jvmArgs.filter { arg -> PROTECTED_PREFIXES.none { arg.startsWith(it) } }
        val defaults = overridableDefaults(dirs, host).filter { def ->
            val key = def.substringBefore('=')
            userArgs.none { it == key || it.startsWith("$key=") }
        }

        val glLibrary = lwjglGlLibrary(renderer)
        val args = mutableListOf("java")
        args += userArgs
        args += defaults
        val heapMb = if (dirs.abi.is64Bit) config.heapMb else minOf(config.heapMb, MAX_HEAP_MB_32BIT)
        args += "-Xms${(config.minHeapMb ?: heapMb).coerceIn(1, heapMb)}M"
        args += "-Xmx${heapMb}M"
        args += "-Dorg.lwjgl.opengl.libname=$glLibrary"
        args += "-Dorg.lwjgl.freetype.libname=${dirs.lwjglNativesDir.absolutePath}/libfreetype.so"
        args += "-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared"
        args += "-Dorg.lwjgl.system.allocator=system"
        if (pick.differsFromRequested && userArgs.none { it.startsWith("-D$SODIUM_LWJGL_CHECK=") }) args += "-D$SODIUM_LWJGL_CHECK=false"
        args += "-XX:ActiveProcessorCount=${host.processors}"
        args += "-javaagent:${File(dirs.componentsDir, "MioLibPatcher/MioLibPatcher.jar").absolutePath}"
        if (pick.isLwjgl2) args += "-Dmiolibpatcher.alc10=true"
        args += "-XX:ErrorFile=${dirs.errorDir.absolutePath}/hs_err_pid%p.log"
        args += "-Dpl.tokenFd=${RuntimePlaceholders.TOKEN_FD}"
        args += "-Dpl.threadDump=${File(dirs.errorDir, GameChannel.THREAD_DUMP_REQUEST).absolutePath}"
        args += legacySkinArgs(profile.minecraftVersion, account, config.playerSkin)
        args += sessionJvmArgs
        args += cacioArgs(dirs.componentsDir, dirs.runtimeMajor == 8)
        args += "-Djava.library.path=${dirs.lwjglNativesDir.absolutePath}:${dirs.nativeLibDir.absolutePath}"

        val values = placeholderValues(profile, account, dirs, host, classpath)
        var sawClasspath = false
        // The official launcher copies the client jar to versions/<loader version id>/<loader version id>.jar, which
        // ${version_name}.jar names; ours stays under the vanilla version's name and has to be listed itself.
        val clientJarName = File(profile.clientJar).name.takeIf { it != "${profile.id}.jar" }
        val ignored = listOfNotNull("\${version_name}.jar", clientJarName, "plboot").joinToString(",")
        val profileJvm = profile.jvmArgs.filterNot { it.contains("java.library.path") }.map { arg ->
            if (arg.contains("\${classpath}")) sawClasspath = true
            if (arg.startsWith("-DignoreList=")) "$arg,$ignored" else arg
        }
        args += profileJvm.map { fill(it, values) }
        if (profile.mainClass == BOOTSTRAP_LAUNCHER) args += "--add-exports=cpw.mods.bootstraplauncher/cpw.mods.bootstraplauncher=ALL-UNNAMED"
        if (!sawClasspath) {
            args += "-cp"
            args += classpath
        }
        args += "-Dorg.lwjgl.librarypath=${dirs.lwjglNativesDir.absolutePath}"
        args += "-Dfml.ignoreInvalidMinecraftCertificates=true"
        args += BOOT_MAIN
        args += profile.mainClass
        args += profile.gameArgs.map { fill(it, values) }
        // GLFW hands every window the game size, but mods that open their own early window (REI's error screen)
        // size it from --width/--height and draw into 854x480 of the surface without them.
        if (!pick.isLwjgl2 && "--width" !in profile.gameArgs) {
            args += listOf("--width", RuntimePlaceholders.WINDOW_WIDTH, "--height", RuntimePlaceholders.WINDOW_HEIGHT)
        }
        if (account.isDemo) args += "--demo"
        quickPlay?.let { args += quickPlayArgs(profile.minecraftVersion, it).orEmpty() }
        return args
    }

    /**
     * True from 1.20 and weekly snapshot 23w14a, which added `--quickPlay*`. Alpha, beta and other ids that are
     * neither a numbered version nor a weekly snapshot count as old.
     */
    fun hasQuickPlay(minecraftVersion: String): Boolean = atLeast(minecraftVersion, listOf(1, 20), WeeklySnapshot(23, 14, 'a'))

    /**
     * True from 1.6 and weekly snapshot 13w16a, the first with `--server`/`--port`. Classic, indev, alpha and beta
     * ids are older; other ids that are neither a numbered version nor a weekly snapshot are April Fools' builds of
     * newer versions.
     */
    fun canJoinServer(minecraftVersion: String): Boolean {
        val id = minecraftVersion.trim()
        if (WeeklySnapshot.parseOrNull(id) == null && MinecraftVersion.parseOrNull(id) == null) return !PRE_RELEASE_ERA.matches(id)
        return atLeast(id, listOf(1, 6), WeeklySnapshot(13, 16, 'a'))
    }

    private val PRE_RELEASE_ERA = Regex("(rd-|inf-|in-|[abc]\\d).*")

    /**
     * True before 1.7.6 and weekly snapshot 14w12a, whose skins and capes come from links Mojang shut down (the
     * versions Prism marks legacyServices). Other ids that are neither a numbered version nor a weekly snapshot are
     * April Fools' builds of newer versions.
     */
    fun usesLegacySkinLinks(minecraftVersion: String): Boolean {
        val id = minecraftVersion.trim()
        WeeklySnapshot.parseOrNull(id)?.let { return it < WeeklySnapshot(14, 12, 'a') }
        val v = MinecraftVersion.parseOrNull(id) ?: return PRE_RELEASE_ERA.matches(id)
        return v < MinecraftVersion(listOf(1, 7, 6), null)
    }

    /**
     * Turns on the boot jar's skin fix (LegacySkins.java) on versions that need it. A Microsoft account's players
     * are looked up online; an offline player stays off the network and shows the skin kept on the phone, if any.
     */
    fun legacySkinArgs(minecraftVersion: String, account: Account, skin: PlayerSkin?): List<String> {
        if (!usesLegacySkinLinks(minecraftVersion)) return emptyList()
        val args = mutableListOf(
            "-Dpl.legacySkins=" + if (account.isOffline) "offline" else "online",
            "-Dpl.legacySkins.player=${account.username}",
        )
        if (!account.isOffline) args += "-Dpl.legacySkins.uuid=${account.uuid.replace("-", "")}"
        else if (skin != null) {
            args += "-Dpl.legacySkins.file=${skin.path}"
            args += "-Dpl.legacySkins.slim=${skin.slim}"
        }
        return args
    }

    private fun atLeast(minecraftVersion: String, release: List<Int>, snapshot: WeeklySnapshot): Boolean {
        val id = minecraftVersion.trim()
        WeeklySnapshot.parseOrNull(id)?.let { return it >= snapshot }
        val v = MinecraftVersion.parseOrNull(id) ?: return false
        return MinecraftVersion(v.parts, null) >= MinecraftVersion(release, null)
    }

    /**
     * Arguments that open [target] on start. Before 1.20 only a server can be joined, with `--server`/`--port`,
     * and before 1.6 nothing; null when [target] can't be opened on this version or its address doesn't parse.
     */
    fun quickPlayArgs(minecraftVersion: String, target: QuickPlay): List<String>? = when (target) {
        is QuickPlay.World ->
            if (hasQuickPlay(minecraftVersion) && target.folder.isNotBlank()) listOf("--quickPlaySingleplayer", target.folder) else null
        is QuickPlay.Server -> ServerAddress.parse(target.address)?.takeIf { canJoinServer(minecraftVersion) }?.let { a ->
            if (hasQuickPlay(minecraftVersion)) listOf("--quickPlayMultiplayer", "${a.uriHost()}:${a.port}")
            else listOf("--server", a.host, "--port", a.port.toString())
        }
    }

    private fun ServerAddress.uriHost() = if (':' in host) "[$host]" else host

    fun placeholderValues(
        profile: LaunchProfile,
        account: Account,
        dirs: EngineDirs,
        host: HostFacts,
        classpath: String,
    ): Map<String, String> = mapOf(
        "auth_access_token" to RuntimePlaceholders.ACCESS_TOKEN,
        "auth_session" to RuntimePlaceholders.ACCESS_TOKEN,
        "auth_player_name" to account.username,
        "auth_uuid" to account.uuid.replace("-", ""),
        "auth_xuid" to (account.xuid ?: "0"),
        "clientid" to "",
        "user_type" to userType(profile.minecraftVersion),
        "user_properties" to "{}",
        "version_name" to profile.id,
        "version_type" to profile.versionType,
        "game_directory" to dirs.gameDir.absolutePath,
        "assets_root" to profile.assetsRoot,
        "game_assets" to profile.gameAssets,
        "assets_index_name" to profile.assetIndex,
        "library_directory" to profile.libraryDirectory,
        // Writable, like upstream's cache dir: profiles point jna.tmpdir and similar extract paths here.
        "natives_directory" to dirs.cacheDir.absolutePath,
        "launcher_name" to host.launcherName,
        "launcher_version" to host.launcherVersion,
        "resolution_width" to RuntimePlaceholders.WINDOW_WIDTH,
        "resolution_height" to RuntimePlaceholders.WINDOW_HEIGHT,
        "classpath_separator" to ":",
        "classpath" to classpath,
    )

    private val PLACEHOLDER = Regex("""\$\{([a-zA-Z0-9_]+)\}""")

    /** Replaces known `${name}` placeholders; unknown ones stay as written. */
    fun fill(arg: String, values: Map<String, String>): String =
        PLACEHOLDER.replace(arg) { m -> values[m.groupValues[1]] ?: m.value }

    const val AWT_WIDTH = 720
    const val AWT_HEIGHT = 600
}
