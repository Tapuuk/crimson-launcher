package com.phonelauncher.engine

import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.PlayerSkin
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.EngineDirs
import com.phonelauncher.engine.launch.GameEnv
import com.phonelauncher.engine.launch.HostFacts
import com.phonelauncher.engine.launch.LaunchArgs
import com.phonelauncher.engine.launch.LwjglVersion
import com.phonelauncher.engine.launch.RuntimePlaceholders
import com.phonelauncher.engine.renderer.EngineRenderer
import com.phonelauncher.core.model.RendererCapability
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LaunchArgsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dirs: EngineDirs
    private lateinit var profile: LaunchProfile

    private val host = HostFacts("16", "Europe/Berlin", "en", 8, "CrimsonLauncher", "0.1.0")
    private val mg = EngineRenderer(
        RendererCapability(RendererId.MOBILEGLUES, "MobileGlues", "4.0", needsVulkan = false),
        engineId = "opengles_mobileglues", graphicsApi = GraphicsApi.OPENGL,
        glLibrary = "libmobileglues.so", eglLibrary = "libmobileglues.so", useSfpew = true, env = mapOf("LIBGL_ES" to "3"),
    )
    private val config = LaunchConfig(
        renderer = RendererId.MOBILEGLUES, graphicsApi = GraphicsApi.OPENGL, heapMb = 2048,
        jvmArgs = listOf("-Xmx9G", "-XX:+UseG1GC", "-Duser.language=fr"), env = mapOf("LIBGL_ES" to "2", "EXTRA" to "1"), reasons = emptyList(),
    )
    private val msa = Account("a", "Steve", "0123456789abcdef0123456789abcdef", "2535", ownsGame = true,
        accessToken = "secret-token", accessTokenExpiresAtEpochMs = 0)
    private val offline = Account("o", "Alex", "f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0", null, ownsGame = false,
        accessToken = "0", accessTokenExpiresAtEpochMs = 0, type = AccountType.OFFLINE)
    private val demo = msa.copy(ownsGame = false)
    private val session = listOf("-javaagent:/s/agent.jar", "-Xlog:gc*:file=/s/gc.log")

    @Before
    fun setUp() {
        val components = tmp.newFolder("components")
        for (v in LwjglVersion.entries) {
            val d = File(components, "lwjgl3/${v.dir}").apply { mkdirs() }
            listOf("lwjgl.jar", "lwjgl-${v.dir}-merged-modules.jar", "lwjgl-openal.jar", "lwjgl-lwjglx.jar", "jsr305.jar").forEach { File(d, it).writeText("") }
        }
        File(components, "caciocavallo17").mkdirs()
        listOf("cacio-shared-1.18-SNAPSHOT.jar", "cacio-tta-1.18-SNAPSHOT.jar").forEach { File(components, "caciocavallo17/$it").writeText("") }
        File(components, "caciocavallo").mkdirs()
        File(components, "caciocavallo/cacio-androidnw-1.10-SNAPSHOT.jar").writeText("")
        dirs = EngineDirs(
            runtimeHome = File("/rt/jre21"), runtimeMajor = 21, nativeLibDir = File("/app/lib/arm64"),
            lwjglNativesDir = File("/files/engine/lwjgl-3.3.3-natives"), componentsDir = components,
            homeDir = File("/files/engine/home"), gameDir = File("/g/instances/i1"), libraryDir = File("/g/libraries"),
            cacheDir = File("/g/cache/jvm-tmp"), sessionDir = File("/g/sessions/i1/s1"), resolvConf = File("/files/engine/resolv.conf"),
            errorDir = File("/g/cache/engine-launch/1"),
        )
        val text = javaClass.classLoader!!.getResource("launch-profile-1.21.4.json")!!.readText()
        profile = Json { ignoreUnknownKeys = true }.decodeFromString(LaunchProfile.serializer(), text)
    }

    private fun build(account: Account = msa, p: LaunchProfile = profile, d: EngineDirs = dirs) =
        LaunchArgs.build(p, account, config.copy(jvmArgs = config.jvmArgs + "-Dfoo=bar"), mg, d, host, session)

    private fun List<String>.after(flag: String) = this[indexOf(flag) + 1]

    @Test
    fun repeatedFlagsWithTheirOwnValuesSurvive() {
        val opens = listOf("--add-opens", "java.base/java.lang=ALL-UNNAMED", "--add-opens", "java.base/java.util=ALL-UNNAMED")
        val args = LaunchArgs.build(profile, msa, config.copy(jvmArgs = config.jvmArgs + opens), mg, dirs, host, session)
        assertTrue(args.toString(), java.util.Collections.indexOfSubList(args, opens) >= 0)
        assertEquals(2, args.count { it == "--add-opens" })
    }

    @Test
    fun aLongerPropertyNameDoesNotDropAnEngineDefault() {
        val args = LaunchArgs.build(profile, msa, config.copy(jvmArgs = listOf("-Duser.home.foo=x")), mg, dirs, host, session)
        assertTrue(args.toString(), args.any { it.startsWith("-Duser.home=") })
        val own = LaunchArgs.build(profile, msa, config.copy(jvmArgs = listOf("-Duser.home=/mine")), mg, dirs, host, session)
        assertEquals(listOf("-Duser.home=/mine"), own.filter { it.startsWith("-Duser.home=") })
    }

    @Test
    fun minimumMemoryGoesToXmsAndNeverAboveTheMaximum() {
        fun xms(min: Int?) = LaunchArgs.build(profile, msa, config.copy(minHeapMb = min), mg, dirs, host, session).single { it.startsWith("-Xms") }
        assertEquals("-Xms512M", xms(512))
        assertEquals("-Xms2048M", xms(null))
        assertEquals("-Xms2048M", xms(9000))
    }

    @Test
    fun buildsTheCommandLineInTheEngineOrder() {
        val args = build()
        assertEquals("java", args.first())
        assertTrue("user args come first", args.indexOf("-XX:+UseG1GC") in 1..3)
        assertTrue(args.contains("-Dfoo=bar"))
        assertFalse("protected args are purged", args.contains("-Xmx9G"))
        assertTrue(args.contains("-Xms2048M") && args.contains("-Xmx2048M"))
        assertTrue("user overrides an engine default", args.contains("-Duser.language=fr") && !args.contains("-Duser.language=en"))
        assertTrue(args.contains("-Dorg.lwjgl.opengl.libname=libSimpleFPEWrapper.so"))
        assertTrue(args.contains("-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared"))
        assertTrue("hs_err stays out of the session folder", args.contains("-XX:ErrorFile=/g/cache/engine-launch/1/hs_err_pid%p.log"))
        assertTrue(args.contains("-Dpl.tokenFd=${RuntimePlaceholders.TOKEN_FD}"))
        assertTrue(args.contains("-Dpl.threadDump=/g/cache/engine-launch/1/thread-dump"))
        assertTrue(args.contains("-Dglfwstub.windowWidth=${RuntimePlaceholders.WINDOW_WIDTH}"))
        assertTrue(args.any { it.startsWith("-javaagent:") && it.endsWith("MioLibPatcher/MioLibPatcher.jar") })
        assertTrue(args.any { it.startsWith("-javaagent:") && it.endsWith("cacio-tta-1.18-SNAPSHOT.jar") })
        assertTrue(args.contains("-Djava.library.path=/files/engine/lwjgl-3.3.3-natives:/app/lib/arm64"))
        assertEquals("the profile's java.library.path is dropped", 1, args.count { it.startsWith("-Djava.library.path=") })
        assertTrue(args.contains("-Djna.tmpdir=/g/cache/jvm-tmp"))
        assertTrue(args.contains("-Dminecraft.launcher.brand=CrimsonLauncher"))
        assertTrue(args.indexOf("-javaagent:/s/agent.jar") < args.indexOf("-cp"))
        assertTrue(args.contains("-Xlog:gc*:file=/s/gc.log"))

        val cp = args.after("-cp").split(':')
        assertTrue(cp[0].endsWith("lwjgl3/3.3.3/lwjgl.jar"))
        assertTrue(cp[1].endsWith("lwjgl3/3.3.3/lwjgl-3.3.3-merged-modules.jar"))
        assertFalse("lwjglx only for LWJGL 2 games", cp.any { it.endsWith("lwjgl-lwjglx.jar") })
        assertTrue(cp.last().endsWith("plboot/plboot.jar"))
        assertEquals("/g/versions/1.21.4/1.21.4.jar", cp[cp.size - 2])
        assertEquals(1, args.count { it == "-cp" })

        val main = args.indexOf("net.minecraft.client.main.Main")
        assertTrue(main > args.indexOf("-cp"))
        assertEquals("the boot class runs the real main", LaunchArgs.BOOT_MAIN, args[main - 1])
        val game = args.drop(main + 1)
        assertEquals("Steve", game.after("--username"))
        assertEquals("1.21.4", game.after("--version"))
        assertEquals("/g/instances/i1", game.after("--gameDir"))
        assertEquals("19", game.after("--assetIndex"))
        assertEquals(RuntimePlaceholders.ACCESS_TOKEN, game.after("--accessToken"))
        assertEquals("2535", game.after("--xuid"))
        assertEquals("msa", game.after("--userType"))
        assertEquals("unknown placeholders stay", "\${quickPlayPath}", game.after("--quickPlayPath"))
        assertFalse(game.contains("--demo"))
        assertFalse("the token never lands in the args", args.any { it.contains("secret-token") })
    }

    @Test
    fun offlinePlayersGetTheirNameUuidAndNoXuid() {
        val game = build(offline).let { it.drop(it.indexOf("net.minecraft.client.main.Main") + 1) }
        assertEquals("Alex", game.after("--username"))
        assertEquals("f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0", game.after("--uuid"))
        assertEquals("0", game.after("--xuid"))
        assertFalse(game.contains("--demo"))
    }

    @Test
    fun demoAccountsGetDemo() {
        assertEquals("--demo", build(demo).last())
    }

    @Test
    fun lwjgl3GamesAreToldTheWindowSize() {
        val game = build().let { it.drop(it.indexOf("net.minecraft.client.main.Main") + 1) }
        assertEquals(RuntimePlaceholders.WINDOW_WIDTH, game.after("--width"))
        assertEquals(RuntimePlaceholders.WINDOW_HEIGHT, game.after("--height"))
        assertEquals("--demo", build(demo).last())

        val own = profile.copy(gameArgs = profile.gameArgs + listOf("--width", "640", "--height", "360"))
        assertEquals(1, build(p = own).count { it == "--width" })

        val old = profile.copy(minecraftVersion = "1.7.10", skippedLibraries = listOf("org.lwjgl.lwjgl:lwjgl:2.9.1-nightly-20131017 (engine supplies LWJGL)"))
        assertFalse(build(p = old, d = dirs.copy(runtimeMajor = 8)).contains("--width"))
    }

    @Test
    fun picksLwjgl343ForEvery34AndAddsLwjglxForLwjgl2() {
        val v341 = profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.4.1 (engine supplies LWJGL)"))
        assertEquals(LwjglVersion.V3_4_3, LaunchArgs.pickLwjgl(v341).version)
        val classified = profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.4.1:unsafe (engine supplies LWJGL)"))
        assertEquals(LwjglVersion.V3_4_3, LaunchArgs.pickLwjgl(classified).version)
        val v343 = profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.4.3 (engine supplies LWJGL)"))
        assertEquals(LwjglVersion.V3_4_3, LaunchArgs.pickLwjgl(v343).version)
        assertEquals(LwjglVersion.V3_4_3, LaunchArgs.pickLwjgl(profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.5.0 (engine supplies LWJGL)"))).version)
        assertEquals(LwjglVersion.V3_4_3, LaunchArgs.pickLwjgl(profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.4.0 (engine supplies LWJGL)"))).version)
        assertEquals(LwjglVersion.V3_3_3, LaunchArgs.pickLwjgl(profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.3.6 (engine supplies LWJGL)"))).version)
        assertTrue(build(p = v343).after("-cp").startsWith(File(dirs.componentsDir, "lwjgl3/3.4.3/lwjgl.jar").path))

        val old = profile.copy(minecraftVersion = "1.7.10", skippedLibraries = listOf("org.lwjgl.lwjgl:lwjgl:2.9.1-nightly-20131017 (engine supplies LWJGL)"))
        val pick = LaunchArgs.pickLwjgl(old)
        assertEquals(LwjglVersion.V3_3_3, pick.version)
        assertTrue(pick.isLwjgl2)
        val args = build(p = old, d = dirs.copy(runtimeMajor = 8))
        assertTrue(args.after("-cp").split(':').dropLast(1).last().endsWith("lwjgl-lwjglx.jar"))
        assertTrue(args.contains("-Dmiolibpatcher.alc10=true"))
        assertTrue(args.contains("-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit"))
        assertTrue(args.any { it.startsWith("-Xbootclasspath/p:") })
        assertEquals("mojang", args.after("--userType"))
        assertEquals(LwjglVersion.V3_3_3, LaunchArgs.pickLwjgl(profile.copy(skippedLibraries = emptyList())).version)
    }

    @Test
    fun queuesInputForLwjgl3GamesOnly() {
        val lwjgl3 = profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:3.2.2 (engine supplies LWJGL)"))
        assertTrue(LaunchArgs.pickLwjgl(lwjgl3).queuesInput)
        assertTrue(LaunchArgs.pickLwjgl(profile.copy(skippedLibraries = emptyList())).queuesInput)
        val lwjgl2 = profile.copy(minecraftVersion = "1.12.2", skippedLibraries = listOf("org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209 (engine supplies LWJGL)"))
        assertFalse(LaunchArgs.pickLwjgl(lwjgl2).queuesInput)
    }

    @Test
    fun turnsOffSodiumsLwjglCheckWhenTheLwjglDiffersFromTheOneTheGameAsksFor() {
        val off = "-D${LaunchArgs.SODIUM_LWJGL_CHECK}=false"
        fun asks(v: String) = profile.copy(skippedLibraries = listOf("org.lwjgl:lwjgl:$v (engine supplies LWJGL)"))
        assertTrue(build(p = asks("3.3.1")).contains(off))
        assertTrue(build(p = asks("3.2.2")).contains(off))
        assertTrue(build(p = asks("3.4.1")).contains(off))
        assertTrue(build(p = asks("3.4.2")).contains(off))
        assertTrue(build(p = asks("3.5.0")).contains(off))
        assertFalse(build(p = asks("3.3.3")).contains(off))
        assertFalse(build(p = asks("3.4.3")).contains(off))
        assertFalse(build(p = asks("2.9.4-nightly-20150209")).contains(off))
        val userOn = LaunchArgs.build(asks("3.3.1"), msa, config.copy(jvmArgs = config.jvmArgs + "-D${LaunchArgs.SODIUM_LWJGL_CHECK}=true"), mg, dirs, host, session)
        assertEquals(listOf("-D${LaunchArgs.SODIUM_LWJGL_CHECK}=true"), userOn.filter { it.contains(LaunchArgs.SODIUM_LWJGL_CHECK) })
    }

    @Test
    fun addsClasspathWhenTheProfileHasNoPlaceholderAndExtendsIgnoreList() {
        val p = profile.copy(jvmArgs = listOf("-DignoreList=bootstraplauncher,securejarhandler", "-DlibraryDirectory=\${library_directory}"))
        val args = build(p = p)
        assertTrue(args.contains("-DignoreList=bootstraplauncher,securejarhandler,1.21.4.jar,plboot"))
        assertTrue(args.contains("-DlibraryDirectory=/g/libraries"))
        assertEquals(1, args.count { it == "-cp" })
    }

    @Test
    fun forgeIgnoreListNamesTheVanillaClientJar() {
        val p = profile.copy(
            id = "1.20.1-forge-47.4.29",
            clientJar = "/g/versions/1.20.1/1.20.1.jar",
            jvmArgs = listOf("-DignoreList=bootstraplauncher,forge-,\${version_name}.jar"),
        )
        val args = build(p = p)
        assertTrue(args.contains("-DignoreList=bootstraplauncher,forge-,1.20.1-forge-47.4.29.jar,1.20.1-forge-47.4.29.jar,1.20.1.jar,plboot"))
    }

    @Test
    fun exportsTheBootstrapLauncherPackageToBoot() {
        val export = "--add-exports=cpw.mods.bootstraplauncher/cpw.mods.bootstraplauncher=ALL-UNNAMED"
        assertTrue(build(p = profile.copy(mainClass = "cpw.mods.bootstraplauncher.BootstrapLauncher")).contains(export))
        assertFalse(build(p = profile.copy(mainClass = "net.minecraft.client.main.Main")).contains(export))
    }

    @Test
    fun userTypeFollowsChatSigning() {
        assertEquals("mojang", LaunchArgs.userType("1.19.2"))
        assertEquals("msa", LaunchArgs.userType("1.19.3"))
        assertEquals("msa", LaunchArgs.userType("26.2"))
        assertEquals("msa", LaunchArgs.userType("24w14a"))
    }

    @Test
    fun envKeepsTheEnginesOwnVariables() {
        val zink = mg.copy(env = mapOf("MESA_GL_VERSION_OVERRIDE" to "4.6COMPAT", "GALLIUM_DRIVER" to "zink"))
        val user = config.copy(
            env = mapOf(
                "JAVA_HOME" to "/evil", "LD_PRELOAD" to "/evil.so", "PATH" to "/evil", "POJAV_NATIVEDIR" to "/evil",
                "POJAVEXEC_EGL" to "evil.so", "MESA_GL_VERSION_OVERRIDE" to "2.1", "MG_DIR_PATH" to "/evil", "FOO" to "1",
                "MESA_VK_WSI_PRESENT_MODE" to "mailbox", "ZINK_DESCRIPTORS" to "lazy", "GALLIUM_DRIVER" to "llvmpipe",
                "MESA_LOADER_DRIVER_OVERRIDE" to "kgsl",
            ),
        )
        val env = GameEnv.build(dirs, zink, user, "/system/bin")
        assertEquals("/rt/jre21", env["JAVA_HOME"])
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertEquals("/rt/jre21/bin:/system/bin", env["PATH"])
        assertEquals("/app/lib/arm64", env["POJAV_NATIVEDIR"])
        assertEquals("libmobileglues.so", env["POJAVEXEC_EGL"])
        assertEquals("4.6COMPAT", env["MESA_GL_VERSION_OVERRIDE"])
        assertEquals("zink", env["GALLIUM_DRIVER"])
        assertFalse(env.containsKey("MESA_LOADER_DRIVER_OVERRIDE"))
        assertTrue(env.getValue("MG_DIR_PATH") != "/evil")
        assertEquals("1", env["FOO"])
        assertEquals("mailbox", env["MESA_VK_WSI_PRESENT_MODE"])
        assertEquals("lazy", env["ZINK_DESCRIPTORS"])
    }

    @Test
    fun envLetsTheConfigOverrideAndSetsTheRendererLibraries() {
        val env = GameEnv.build(dirs, mg, config, "/system/bin")
        assertEquals("2", env["LIBGL_ES"])
        assertEquals("1", env["EXTRA"])
        assertEquals("libmobileglues.so", env["POJAVEXEC_EGL"])
        assertEquals("libmobileglues.so", env["SFPEW_EGL"])
        assertEquals("opengles_mobileglues", env["AMETHYST_RENDERER"])
        assertEquals("/rt/jre21/bin:/system/bin", env["PATH"])
        assertTrue(env.getValue("LD_LIBRARY_PATH").startsWith("/rt/jre21/lib/jli:/rt/jre21/lib:"))
        assertTrue(env.getValue("LD_LIBRARY_PATH").endsWith(":/app/lib/arm64:/files/engine/lwjgl-3.3.3-natives"))
        assertFalse(GameEnv.build(dirs, null, null, null).containsKey("POJAVEXEC_EGL"))
    }

    @Test
    fun quickPlayGoesAfterTheGameArguments() {
        val args = LaunchArgs.build(profile, msa, config, mg, dirs, host, session, quickPlay = com.phonelauncher.core.model.QuickPlay.World("Fixture World"))
        assertEquals(listOf("--quickPlaySingleplayer", "Fixture World"), args.takeLast(2))
        assertTrue(args.indexOf("--quickPlaySingleplayer") > args.indexOf(LaunchArgs.BOOT_MAIN))
        assertFalse(build().contains("--quickPlaySingleplayer"))
    }

    @Test
    fun versionsBefore176GetTheSkinFix() {
        listOf("1.5.2", "1.7.2", "1.7.5", "1.7.6-pre2", "14w11a", "13w16a", "b1.7.3", "a1.2.6", "c0.30_01c", "rd-132211", "inf-20100618")
            .forEach { assertTrue(it, LaunchArgs.usesLegacySkinLinks(it)) }
        listOf("1.7.6", "1.7.10", "1.8.9", "1.21.4", "14w25a", "26.1", "1.RV-Pre1", "1.14_combat-212796")
            .forEach { assertFalse(it, LaunchArgs.usesLegacySkinLinks(it)) }
    }

    @Test
    fun theSkinFixLooksUpMicrosoftPlayersAndKeepsOfflineOnesOnThePhone() {
        val old = profile.copy(minecraftVersion = "1.5.2")
        val online = LaunchArgs.build(old, msa, config, mg, dirs, host, session)
        assertTrue(online.containsAll(listOf("-Dpl.legacySkins=online", "-Dpl.legacySkins.player=Steve", "-Dpl.legacySkins.uuid=0123456789abcdef0123456789abcdef")))
        val skin = PlayerSkin("/g/skins/abc.png", slim = true)
        val off = LaunchArgs.build(old, offline, config.copy(playerSkin = skin), mg, dirs, host, session)
        assertTrue(off.containsAll(listOf("-Dpl.legacySkins=offline", "-Dpl.legacySkins.player=Alex", "-Dpl.legacySkins.file=/g/skins/abc.png", "-Dpl.legacySkins.slim=true")))
        assertFalse(off.any { it.startsWith("-Dpl.legacySkins.uuid") })
        assertTrue("1.21.4 has no fix", build().none { it.startsWith("-Dpl.legacySkins") })
        val userTried = LaunchArgs.build(profile, msa, config.copy(jvmArgs = config.jvmArgs + "-Dpl.legacySkins=online"), mg, dirs, host, session)
        assertTrue("players can't turn it on themselves", userTried.none { it.startsWith("-Dpl.legacySkins") })
    }
}
