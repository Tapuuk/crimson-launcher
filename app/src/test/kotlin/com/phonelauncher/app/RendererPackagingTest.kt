package com.phonelauncher.app

import com.phonelauncher.autosetup.AutoSetupRules
import com.phonelauncher.core.model.Abi
import com.phonelauncher.engine.launch.GameEnv
import com.phonelauncher.engine.renderer.RendererCatalogParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Auto-setup may only name renderers the engine knows, and every library they load must be in the APK. */
class RendererPackagingTest {
    private val rules = AutoSetupRules.parse(File("../autosetup/src/main/assets/${AutoSetupRules.ASSET_PATH}").readText())
    private val catalogText = File("../engine/src/main/assets/${RendererCatalogParser.ASSET}").readText()
    private val libs = File(System.getProperty("pl.mergedNativeLibs") ?: error("run through Gradle: testDebugUnitTest sets pl.mergedNativeLibs"))
    private val abis = listOf(Abi.ARM64_V8A, Abi.ARMEABI_V7A)

    /** Libraries that a gpuEnv variable makes the engine load, by ABI. */
    private val gpuEnvLibraries = mapOf(
        GameEnv.LOAD_TURNIP to mapOf(Abi.ARM64_V8A to listOf(GameEnv.TURNIP_LIBRARY)),
        GameEnv.MG_ANGLE to abis.associateWith { listOf("libGLESv2_angle.so", "libEGL_angle.so") },
    )

    private fun rendererLibraries(abi: Abi): Map<String, List<String>> =
        RendererCatalogParser.parse(catalogText, abi).associate { r ->
            r.id.id to listOfNotNull(r.glLibrary, r.eglLibrary, "libSimpleFPEWrapper.so".takeIf { r.useSfpew }).filter { it != GameEnv.SYSTEM_EGL }
        }

    private fun gpuEnvLibraries(abi: Abi): List<String> = rules.renderers.flatMap { it.gpuEnv }.flatMap { it.env.keys }
        .flatMap { key -> gpuEnvLibraries[key]?.get(abi) ?: if (key in gpuEnvLibraries) emptyList() else error("no library known for gpuEnv $key") }

    @Test
    fun everyRendererTheRulesNameIsInTheEngineCatalog() {
        val catalog = abis.flatMap { rendererLibraries(it).keys }.toSet()
        val named = (rules.renderers.map { it.id } + rules.eras.flatMap { it.renderers } + rules.lastResort).toSet()
        assertEquals(emptySet<String>(), named - catalog)
    }

    @Test
    fun everyLibraryTheRulesCanLoadIsPackaged() {
        assertTrue("no merged native libraries at $libs", libs.isDirectory)
        val missing = abis.flatMap { abi ->
            val ruled = rules.renderers.filter { abi.androidName in it.abis }.map { it.id }
            val renderer = rendererLibraries(abi).filterKeys { it in ruled }.values.flatten()
            (renderer + gpuEnvLibraries(abi)).distinct().filterNot { File(libs, "${abi.androidName}/$it").isFile }.map { "${abi.androidName}/$it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun arm64RendererLibrariesLoadOn16KbPages() {
        val names = (rendererLibraries(Abi.ARM64_V8A).values.flatten() + gpuEnvLibraries(Abi.ARM64_V8A)).distinct()
        val small = names.map { File(libs, "arm64-v8a/$it") }.filter { it.isFile }.mapNotNull { f -> minLoadAlign(f).takeIf { it < 0x4000 }?.let { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), small)
    }

    /** Smallest p_align of the PT_LOAD segments of a little-endian ELF64 file. */
    private fun minLoadAlign(file: File): Long = RandomAccessFile(file, "r").use { f ->
        fun u16(at: Long): Int { f.seek(at); return f.read() or (f.read() shl 8) }
        fun u64(at: Long): Long { f.seek(at); return (0 until 8).fold(0L) { acc, i -> acc or (f.read().toLong() shl (8 * i)) } }
        fun u32(at: Long): Long { f.seek(at); return (0 until 4).fold(0L) { acc, i -> acc or (f.read().toLong() shl (8 * i)) } }
        f.seek(4)
        check(f.read() == 2) { "${file.name} is not ELF64" }
        val phoff = u64(0x20)
        val size = u16(0x36)
        val count = u16(0x38)
        (0 until count).map { phoff + it * size }.filter { u32(it) == 1L }.minOf { u64(it + 0x30) }
    }
}
