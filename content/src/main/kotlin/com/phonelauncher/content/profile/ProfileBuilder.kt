package com.phonelauncher.content.profile

import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.ResolvedLibrary
import com.phonelauncher.content.minecraft.RuleEnv
import com.phonelauncher.content.minecraft.Rules
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.LaunchProfile
import java.io.File

data class ProfileInputs(
    val vanilla: VersionJson,
    /** The loader's version JSON (`inheritsFrom` the vanilla id), or null for vanilla. */
    val loaderJson: VersionJson?,
    val loader: Loader,
    val loaderVersion: String?,
    val clientJar: File,
    val libraryDirectory: File,
    val assetsRoot: File,
    val gameAssets: File,
    /** Where a resolved library lives on disk. */
    val libraryFile: (ResolvedLibrary) -> File,
)

object ProfileBuilder {
    /** What the official launcher passes for versions that predate the `arguments` block. */
    val LEGACY_JVM_ARGS = listOf(
        "-Djava.library.path=\${natives_directory}",
        "-Dminecraft.launcher.brand=\${launcher_name}",
        "-Dminecraft.launcher.version=\${launcher_version}",
        "-cp",
        "\${classpath}",
    )

    /** Loader libraries come first so a loader's copy of a library replaces vanilla's. */
    fun libraries(vanilla: VersionJson, loaderJson: VersionJson?, env: RuleEnv = RuleEnv()) =
        Libraries.select(loaderJson?.libraries.orEmpty() + vanilla.libraries, env)

    fun build(input: ProfileInputs, env: RuleEnv = RuleEnv()): LaunchProfile {
        val vanilla = input.vanilla
        val child = input.loaderJson
        val (libs, skipped) = libraries(vanilla, child, env)

        // RuleEnv has no features, so demo, quick play and custom resolution args are dropped; the engine adds --demo itself.
        val vanillaJvm = vanilla.arguments?.jvm?.let { Rules.arguments(it, env) } ?: LEGACY_JVM_ARGS
        val vanillaGame = vanilla.arguments?.game?.let { Rules.arguments(it, env) }
            ?: vanilla.minecraftArguments?.let(::splitArgs).orEmpty()
        val gameArgs = when {
            child?.minecraftArguments != null -> splitArgs(child.minecraftArguments)
            else -> vanillaGame + child?.arguments?.game?.let { Rules.arguments(it, env) }.orEmpty()
        }
        val jvmArgs = vanillaJvm + child?.arguments?.jvm?.let { Rules.arguments(it, env) }.orEmpty()

        val clientPath = input.clientJar.absolutePath
        return LaunchProfile(
            id = child?.id ?: vanilla.id,
            minecraftVersion = vanilla.id,
            loader = input.loader,
            loaderVersion = input.loaderVersion,
            mainClass = child?.mainClass ?: vanilla.mainClass ?: error("No main class in ${vanilla.id}"),
            javaMajorVersion = child?.javaVersion?.majorVersion ?: vanilla.javaVersion?.majorVersion ?: DEFAULT_JAVA,
            classpath = libs.map { input.libraryFile(it).absolutePath } + clientPath,
            clientJar = clientPath,
            libraryDirectory = input.libraryDirectory.absolutePath,
            assetsRoot = input.assetsRoot.absolutePath,
            assetIndex = vanilla.assetIndex?.id ?: vanilla.assets ?: "legacy",
            gameAssets = input.gameAssets.absolutePath,
            versionType = vanilla.type ?: "release",
            jvmArgs = jvmArgs,
            gameArgs = gameArgs,
            skippedLibraries = skipped.map { it.toString() },
        )
    }

    private fun splitArgs(s: String): List<String> = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Versions older than the javaVersion field all run on Java 8. */
    const val DEFAULT_JAVA = 8
}
