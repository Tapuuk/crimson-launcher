package com.phonelauncher.engine

import android.content.Context
import android.content.res.AssetManager
import android.os.Process
import com.phonelauncher.core.model.Abi
import com.phonelauncher.engine.launch.LwjglVersion
import com.phonelauncher.engine.runtime.RuntimeManager
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * The engine's own files under `<filesDir>/engine`: assets unpacked once per app install or update,
 * LWJGL natives (read-only, as API 37 requires), and `home/` used as `user.home`, whose `.minecraft`
 * links to the launcher root so installers and mods that look there find the shared folders.
 */
class EngineFiles(private val context: Context) {
    val base = File(context.filesDir, "engine")
    val components = File(base, "components")
    val home = File(base, "home")
    val resolvConf = File(base, "resolv.conf")
    val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
    /** The ABI this process runs as: arm64 on 64-bit phones, armv7 on 32-bit ones. */
    val abi: Abi = processAbi()

    fun lwjglNatives(version: LwjglVersion) = File(base, "lwjgl-${version.dir}-natives")

    /**
     * Unpacks assets when the APK changed since the last unpack, removing every LWJGL version an older build unpacked,
     * and unpacks LWJGL 3.3.3, which installers use too. Call off the main thread.
     */
    @Synchronized
    fun ensure(launcherRoot: File) {
        val stamp = apkStamp()
        val marker = File(base, ".unpacked")
        if (!marker.isFile || marker.readText() != stamp) {
            RuntimeManager.makeWritableRecursively(base)
            for (dir in COMPONENT_DIRS) {
                File(components, dir).deleteRecursively()
                if (dir != "lwjgl3") copyAssetDir(context.assets, "components/$dir", File(components, dir))
            }
            base.listFiles { f -> f.name.startsWith("lwjgl-") && f.name.endsWith("-natives") }.orEmpty().forEach { it.deleteRecursively() }
            context.assets.open("resolv.conf").use { input -> resolvConf.outputStream().use { input.copyTo(it) } }
            marker.writeText(stamp)
        }
        ensureLwjgl(LwjglVersion.V3_3_3)
        linkHome(launcherRoot)
        val profiles = File(launcherRoot, "launcher_profiles.json")
        if (!profiles.isFile) {
            launcherRoot.mkdirs()
            context.assets.open("launcher_profiles.json").use { input -> profiles.outputStream().use { input.copyTo(it) } }
        }
    }

    /** Unpacks one LWJGL version's jars and natives the first time a launch picks it after an install or update. */
    @Synchronized
    fun ensureLwjgl(version: LwjglVersion) {
        val jars = File(components, "lwjgl3/${version.dir}")
        val marker = File(jars, ".unpacked")
        val stamp = apkStamp()
        if (marker.isFile && marker.readText() == stamp) return
        val natives = lwjglNatives(version)
        RuntimeManager.makeWritableRecursively(natives)
        natives.deleteRecursively()
        jars.deleteRecursively()
        copyAssetDir(context.assets, "components/lwjgl3/${version.dir}", jars)
        copyAssetDir(context.assets, "components/lwjgl-${version.dir}-natives/${abi.androidName}", natives)
        linkSharedNatives(version)
        RuntimeManager.makeNativeLibsReadOnly(natives)
        marker.writeText(stamp)
    }

    private fun apkStamp() = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()

    /**
     * The APK ships a library that several LWJGL versions share once; [version]'s folder gets a hard link to it, or a
     * copy from the APK when the version that holds it is not unpacked.
     */
    private fun linkSharedNatives(version: LwjglVersion) {
        val prefix = "components/lwjgl-${version.dir}-natives/${abi.androidName}/"
        val lines = runCatching { context.assets.open(SHARED_NATIVES).bufferedReader().readLines() }.getOrDefault(emptyList())
        for (line in lines) {
            val (dropped, kept) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: continue
            if (!dropped.startsWith(prefix)) continue
            val target = unpackedNative(dropped)
            val source = unpackedNative(kept)
            target.parentFile?.mkdirs()
            Files.deleteIfExists(target.toPath())
            if (source.isFile) {
                runCatching { Files.createLink(target.toPath(), source.toPath()) }.getOrElse { source.copyTo(target) }
            } else {
                context.assets.open(kept).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    /** `components/lwjgl-X-natives/<abi>/lib.so` in the APK is unpacked to `lwjgl-X-natives/lib.so`. */
    private fun unpackedNative(assetPath: String) = File(base, assetPath.removePrefix("components/").replace("/${abi.androidName}/", "/"))

    private fun linkHome(launcherRoot: File) {
        // lwjgl3ify writes a Linux desktop entry under $HOME/.local/share and stops the game when the folder is missing.
        File(home, ".local/share").mkdirs()
        val link = File(home, ".minecraft").toPath()
        if (Files.isSymbolicLink(link) && Files.readSymbolicLink(link).toString() == launcherRoot.absolutePath) return
        Files.deleteIfExists(link)
        Files.createSymbolicLink(link, launcherRoot.toPath())
    }

    companion object {
        fun processAbi(): Abi = if (Process.is64Bit()) Abi.ARM64_V8A else Abi.ARMEABI_V7A
        const val SHARED_NATIVES = "components/lwjgl-shared-natives.txt"
        val COMPONENT_DIRS = listOf("caciocavallo", "caciocavallo17", "lwjgl3", "MioLibPatcher", "forge_installer", "security", "plboot")

        fun copyAssetDir(assets: AssetManager, path: String, target: File) {
            val children = assets.list(path).orEmpty()
            if (children.isEmpty()) {
                val ok = runCatching {
                    assets.open(path).use { input ->
                        target.parentFile?.mkdirs()
                        target.outputStream().use { input.copyTo(it) }
                    }
                }.isSuccess
                if (!ok && !target.isDirectory) throw IOException("Engine asset missing: $path")
                return
            }
            target.mkdirs()
            for (child in children) copyAssetDir(assets, "$path/$child", File(target, child))
        }
    }
}
