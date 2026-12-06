import java.security.MessageDigest
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val amethyst = rootProject.file("third_party/amethyst/app_pojavlauncher")
val amethystAssets = File(amethyst, "src/main/assets")

/** Renderer, audio and SDL AARs with arm64 and armv7 .so files. :app packages them; the instrumented tests here do too. */
val engineAars = listOf(
    "MobileGlues-release.aar",
    "SimpleFPEWrapper-release.aar",
    "kopper-zink-release.aar",
    "spirv-cross-natives.aar",
    "SDL-release.aar",
    "krypton-release.aar",
    "turnip-release.aar",
).map { rootProject.file("natives/aar/$it") } + listOf("openal-soft-release.aar", "angle-release.aar").map { File(amethyst, "libs/$it") }

/**
 * LWJGL native AARs, arm64 rebuilt for 16 KB pages, ship their natives as assets; only the ARM ones are copied into ours.
 * 3.4.3, which Amethyst lacks, is all ours (natives/aar/repack.py) and also carries its jars under components/lwjgl3/.
 * It serves every game that asks for 3.4.x, so Amethyst's 3.4.1 is not shipped.
 * The 3.3.3 AAR carries a merged jar whose GLCapabilities matches our natives (lwjgl/merge-jars-3.3.3.sh); it replaces Amethyst's.
 */
val lwjglNativeAars = listOf("lwjgl-3.3.3-natives-release.aar", "lwjgl-3.4.3-natives-release.aar").map { rootProject.file("natives/aar/$it") }

android {
    namespace = "com.phonelauncher.engine"
    ndkVersion = "27.3.13750724"

    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        providers.gradleProperty("appIdSuffix").orNull?.let { testApplicationId = "com.phonelauncher.engine$it.test" }
        externalNativeBuild {
            ndkBuild {
                arguments("APP_SHORT_COMMANDS=true")
            }
        }
    }

    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    buildFeatures {
        prefab = true
        buildConfig = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += listOf("lib/armeabi/**", "lib/x86/**", "lib/x86_64/**")
        }
    }
}

/**
 * Amethyst's prebuilt jniLibs, with the libraries rebuilt for 16 KB pages under natives/jniLibs taking their place.
 * Its Turnip is left out for natives/aar/turnip-release.aar, and its 4 KB timeline-semaphore layer, which :app also
 * leaves out, would put the test APK in page-size compat mode.
 */
abstract class StageJniLibs : DefaultTask() {
    @get:InputDirectory
    abstract val amethystLibs: DirectoryProperty

    @get:InputDirectory
    abstract val rebuiltLibs: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @TaskAction
    fun run() {
        val rebuilt = rebuiltLibs.get().asFileTree.map { it.relativeTo(rebuiltLibs.get().asFile).invariantSeparatorsPath }.toSet()
        fs.sync {
            from(amethystLibs) {
                exclude { it.relativePath.pathString in rebuilt }
                exclude("**/libvulkan_freedreno.so", "**/libVkLayer_khronos_timeline_semaphore.so")
            }
            from(rebuiltLibs)
            into(output)
        }
    }
}

val stageJniLibs = tasks.register<StageJniLibs>("stageJniLibs") {
    amethystLibs.set(File(amethyst, "src/main/jniLibs"))
    rebuiltLibs.set(rootProject.file("natives/jniLibs"))
    output.set(layout.buildDirectory.dir("staged/jniLibs"))
}

abstract class SyncEngineAssets : DefaultTask() {
    @get:InputDirectory
    abstract val source: DirectoryProperty

    @get:InputFiles
    abstract val nativeAars: ConfigurableFileCollection

    @get:InputFile
    abstract val glfwSource: RegularFileProperty

    @get:InputFile
    abstract val glfwPatch: RegularFileProperty

    @get:InputFile
    abstract val glfwPatchScript: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun run() {
        fs.sync {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            from(source) {
                include(
                    "components/caciocavallo/**",
                    "components/caciocavallo17/**",
                    "components/lwjgl3/**",
                    "components/MioLibPatcher/**",
                    "components/forge_installer/**",
                    "components/security/**",
                    "launcher_profiles.json",
                    "resolv.conf",
                    "licenses/**",
                )
                exclude("components/lwjgl3/3.4.1/**", "components/lwjgl3/3.3.3/lwjgl-3.3.3-merged-modules.jar")
            }
            nativeAars.forEach { aar ->
                from(archives.zipTree(aar)) {
                    include("assets/components/lwjgl-*-natives/arm64-v8a/**", "assets/components/lwjgl-*-natives/armeabi-v7a/**", "assets/components/lwjgl3/**", "assets/licenses/**")
                    // LWJGL 2 games always get 3.3.3, whose lwjglx is the one on their classpath.
                    exclude("assets/components/lwjgl3/3.4.3/lwjgl-lwjglx.jar")
                    eachFile { path = path.removePrefix("assets/") }
                    includeEmptyDirs = false
                }
            }
            into(output)
        }
        dedupeNatives(output.get().asFile)
        patchGlfw(output.get().asFile)
    }

    /**
     * Amethyst's GLFW shim lets the context version a renderer reports drop below the one it promises (MobileGlues
     * 4.0 became 3.0), so Forge 1.20.1 refused mods that need OpenGL 3.2. In fullscreen its glfwGetWindowMonitor
     * returned a handle no monitor has, so Sodium's Video Settings crashed. The 3.3.3 jar is prebuilt in the submodule,
     * so its GLFW classes are rebuilt from the submodule's source with natives/lwjgl/patches applied.
     */
    private fun patchGlfw(root: File) {
        val jar = root.resolve("components/lwjgl3/3.3.3/lwjgl-3.3.3-merged-modules.jar")
        exec.exec {
            commandLine("bash", glfwPatchScript.get().asFile.path, glfwSource.get().asFile.path, glfwPatch.get().asFile.path, jar.path)
            environment("JAVA_HOME", System.getProperty("java.home"))
        }
    }

    /**
     * Keeps one copy of a native library that more than one LWJGL version ships byte for byte, and lists the
     * dropped paths in [SHARED_NATIVES] (`dropped=kept`, asset paths) so EngineFiles links them back on unpack.
     */
    private fun dedupeNatives(root: File) {
        val dirs = root.resolve("components").listFiles { f -> f.name.startsWith("lwjgl-") && f.name.endsWith("-natives") }
            .orEmpty().sortedBy { it.name }.flatMap { listOf(it.resolve("arm64-v8a"), it.resolve("armeabi-v7a")) }.filter { it.isDirectory }
        val seen = LinkedHashMap<String, File>()
        val lines = mutableListOf<String>()
        for (dir in dirs) {
            for (f in dir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }) {
                val key = f.name + ":" + MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
                val kept = seen[key]
                if (kept == null) {
                    seen[key] = f
                } else {
                    lines += "${f.relativeTo(root).invariantSeparatorsPath}=${kept.relativeTo(root).invariantSeparatorsPath}"
                    f.delete()
                }
            }
        }
        root.resolve(SHARED_NATIVES).writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"))
    }

    companion object {
        const val SHARED_NATIVES = "components/lwjgl-shared-natives.txt"
    }
}

// Unmodified engine assets are copied from the submodule into build/, so nothing is written inside it.
val syncEngineAssets = tasks.register<SyncEngineAssets>("syncEngineAssets") {
    source.set(amethystAssets)
    nativeAars.from(lwjglNativeAars)
    glfwSource.set(rootProject.file("third_party/amethyst/jre_lwjgl3glfw/lwjgl-3.3.3/src/main/java/org/lwjgl/glfw/GLFW.java"))
    glfwPatch.set(rootProject.file("natives/lwjgl/patches/glfw-3.3.3.patch"))
    glfwPatchScript.set(rootProject.file("natives/lwjgl/patch-glfw.sh"))
    output.set(layout.buildDirectory.dir("generated/engineAssets"))
}

/** The game JVM's boot class (src/boot/java), built for Java 8 and shipped as components/plboot/plboot.jar. */
val compileBootJava = tasks.register<JavaCompile>("compileBootJava") {
    source = fileTree("src/boot/java")
    classpath = files()
    destinationDirectory.set(layout.buildDirectory.dir("boot/classes"))
    options.release.set(8)
    options.compilerArgs.add("-Xlint:-options")
}

val bootTestJar = tasks.register<Jar>("bootTestJar") {
    from(compileBootJava)
    archiveFileName.set("plboot-test.jar")
    destinationDirectory.set(layout.buildDirectory.dir("boot/test"))
}

dependencies {
    testImplementation(files(bootTestJar))
}

abstract class PackBootJar : DefaultTask() {
    @get:InputDirectory
    abstract val classes: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        val root = classes.get().asFile
        val jar = output.get().asFile.resolve("components/plboot/plboot.jar")
        jar.parentFile.mkdirs()
        JarOutputStream(jar.outputStream(), Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        }).use { out ->
            root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                out.putNextEntry(JarEntry(f.relativeTo(root).invariantSeparatorsPath).apply { time = 0 })
                f.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
}

val packBootJar = tasks.register<PackBootJar>("packBootJar") {
    classes.set(compileBootJava.flatMap { it.destinationDirectory })
    output.set(layout.buildDirectory.dir("generated/bootAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(syncEngineAssets, SyncEngineAssets::output)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(stageJniLibs, StageJniLibs::output)
        variant.sources.assets?.addGeneratedSourceDirectory(packBootJar, PackBootJar::output)
    }
}

// ndk-build reads androidnsbypass's prefab package, which AGP only orders after the package's configure step.
tasks.matching { it.name.startsWith("configureNdkBuild") }.configureEach {
    dependsOn(if ("Release" in name) ":engine:androidnsbypass:prefabReleasePackage" else ":engine:androidnsbypass:prefabDebugPackage")
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(project(":engine:androidnsbypass"))
    implementation(libs.bytehook)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.xz)
    implementation(libs.jna) { artifact { type = "aar" } }
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(files(compileBootJava.flatMap { it.destinationDirectory }))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.okhttp)
    androidTestImplementation(project(":content"))
    engineAars.forEach { androidTestImplementation(files(it)) }
}

// Lwjgl333CapsAbiTest reads the packaged LWJGL jars and natives.
tasks.withType<Test>().configureEach {
    val assets = syncEngineAssets.flatMap { it.output }
    inputs.dir(assets).withPropertyName("engineAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dpl.engineAssets=${assets.get().asFile.path}") }
}
