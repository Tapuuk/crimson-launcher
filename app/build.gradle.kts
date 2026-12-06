import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// The in-app updater offers a release whose versionCode is higher, so every commit counts up. 1 without git.
val commitCount: Int = runCatching {
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        workingDir = rootDir
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().toInt()
}.getOrDefault(1)

android {
    namespace = "com.phonelauncher.app"
    // Lets AGP strip debug info from every packaged .so, prebuilt AARs included.
    ndkVersion = "27.3.13750724"

    fun prop(name: String): String = providers.gradleProperty(name).orNull ?: localProps.getProperty(name, "")

    defaultConfig {
        applicationId = "com.crimsonlauncher"
        versionCode = commitCount
        versionName = prop("releaseVersionName").ifBlank { if (commitCount <= 1) "1.0.0" else "1.0.${commitCount - 1}" }
        // The public repo whose GitHub releases the updater reads.
        buildConfigField("String", "UPDATE_REPO", "\"${providers.gradleProperty("updateRepo").orNull ?: "Tapuuk/crimson-launcher"}\"")
        buildConfigField("String", "MSA_CLIENT_ID", "\"${prop("msa.clientId")}\"")
        manifestPlaceholders["authScheme"] = "com.crimsonlauncher"
        buildConfigField("String", "AUTH_SCHEME", "\"com.crimsonlauncher\"")
    }

    signingConfigs {
        create("release") {
            if (prop("signing.storeFile").isNotBlank()) {
                fun secret(name: String, envName: String): String =
                    prop(name).ifBlank {
                        prop("${name}File").takeIf { it.isNotBlank() }?.let { file(it).readText().trim() }
                            ?: providers.environmentVariable(envName).orNull.orEmpty()
                    }
                storeFile = file(prop("signing.storeFile"))
                storePassword = secret("signing.storePassword", "SIGNING_STORE_PASSWORD")
                keyAlias = prop("signing.keyAlias")
                keyPassword = secret("signing.keyPassword", "SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += listOf("arm64-v8a", "armeabi-v7a").flatMap { abi ->
                listOf("libbytehook.so", "libc++_shared.so", "libshadowhook.so").map { "lib/$abi/$it" }
            }
            excludes += listOf(
                "lib/armeabi/**",
                "lib/x86/**",
                "lib/x86_64/**",
                "lib/mips/**",
                "lib/mips64/**",
                "**/libVkLayer_khronos_timeline_semaphore.so",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        // The world-picture check runs in the live matrix and in a unit test.
        getByName("test").kotlin.srcDir("src/testShared/kotlin")
        getByName("androidTest").kotlin.srcDir("src/testShared/kotlin")
        named("androidTest") { assets.directories.add("build/crashProbe/assets") }
    }

    buildTypes {
        // -PappIdSuffix=.j installs beside other checkouts' builds on a shared emulator.
        // The sign-in redirect scheme follows it, so only this build answers its own sign-in.
        val suffix = providers.gradleProperty("appIdSuffix").orNull
        fun com.android.build.api.dsl.ApplicationBuildType.withSuffix() {
            if (suffix == null) return
            applicationIdSuffix = suffix
            val scheme = "com.crimsonlauncher" + suffix.filter { it.isLetterOrDigit() }.lowercase()
            manifestPlaceholders["authScheme"] = scheme
            buildConfigField("String", "AUTH_SCHEME", "\"$scheme\"")
        }
        debug { withSuffix() }
        release {
            withSuffix()
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // signing.* properties sign with the release key; -PdebugSignedRelease=true signs with the debug key for testing.
            signingConfig = when {
                prop("signing.storeFile").isNotBlank() -> signingConfigs.getByName("release")
                providers.gradleProperty("debugSignedRelease").orNull == "true" -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
}

// RendererPackagingTest reads the native libraries this APK packages.
tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
        dependsOn("mergeDebugNativeLibs")
        systemProperty("pl.mergedNativeLibs", layout.buildDirectory.dir("intermediates/merged_native_libs/debug/mergeDebugNativeLibs/out/lib").get().asFile.absolutePath)
    }
}

// Lint reads the KSP and Hilt output directories of the test variants as source roots but declares no dependency on
// the tasks that rewrite them, so with --continue and parallel execution it analysed files that were being deleted
// and regenerated ("No such file or directory", half-written classes). Run it after them.
listOf("UnitTest", "AndroidTest").forEach { type ->
    tasks.matching { it.name == "lintAnalyzeDebug$type" }.configureEach {
        dependsOn("kspDebug${type}Kotlin", "hiltJavaCompileDebug$type")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:storage"))
    implementation(project(":core:net"))
    implementation(project(":engine"))
    // Rebuilt for 16 KB pages from the Amethyst AARs by natives/aar/repack.py.
    implementation(files("../natives/aar/MobileGlues-release.aar"))
    implementation(files("../natives/aar/SimpleFPEWrapper-release.aar"))
    implementation(files("../natives/aar/kopper-zink-release.aar"))
    implementation(files("../third_party/amethyst/app_pojavlauncher/libs/openal-soft-release.aar"))
    implementation(files("../natives/aar/spirv-cross-natives.aar"))
    implementation(files("../natives/aar/SDL-release.aar"))
    implementation(files("../natives/aar/krypton-release.aar"))
    implementation(files("../natives/aar/turnip-release.aar"))
    // ANGLE as Amethyst ships it; its arm64 libraries already have 16 KB LOAD alignment.
    implementation(files("../third_party/amethyst/app_pojavlauncher/libs/angle-release.aar"))
    implementation(project(":device"))
    implementation(project(":autosetup"))
    implementation(project(":content"))
    implementation(project(":auth"))
    implementation(project(":compat"))
    implementation(project(":diagnostics"))
    implementation(project(":crashdoctor"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3.expressive)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.browser)
    // Installs src/main/baseline-prof.txt on the first run of a sideloaded build, which the store would otherwise do.
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.robolectric)
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    testImplementation(libs.androidx.work.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.okhttp.tls)
}

abstract class CopyNoticeTask : DefaultTask() {
    @get:InputFile
    abstract val notice: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val raw = outputDir.get().dir("raw").asFile
        raw.mkdirs()
        notice.get().asFile.copyTo(raw.resolve("notice.txt"), overwrite = true)
    }
}

val copyNotice = tasks.register<CopyNoticeTask>("copyNotice") {
    notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
}

androidComponents {
    // The fakes the screen tests use live in the debug source set.
    beforeVariants(selector().withBuildType("release")) {
        it.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = false
    }
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(copyNotice, CopyNoticeTask::outputDir)
    }
}

// CrashHandlerTest's native probe, built with the NDK's clang for the arm64 emulators; it compiles in the engine's crash_capture.c.
val segvProbe = tasks.register<Exec>("segvProbe") {
    val ndk = File(androidComponents.sdkComponents.sdkDirectory.get().asFile, "ndk/${android.ndkVersion}")
    val os = System.getProperty("os.name").lowercase()
    val host = when {
        os.startsWith("windows") -> "windows"
        os.startsWith("mac") -> "darwin"
        else -> "linux"
    }
    val prebuilt = File(ndk, "toolchains/llvm/prebuilt").listFiles()?.firstOrNull { it.name.startsWith("$host-") }
        ?: File(ndk, "toolchains/llvm/prebuilt/$host-x86_64")
    val clang = File(prebuilt, "bin/aarch64-linux-android26-clang" + if (host == "windows") ".cmd" else "")
    val jni = rootProject.file("engine/src/main/jni")
    val sources = listOf(file("src/androidTestNative/segv_probe.c"), File(jni, "crash_capture.c"))
    val out = layout.buildDirectory.file("crashProbe/assets/libsegvprobe.so").get().asFile
    inputs.files(sources, File(jni, "plhook.h"))
    outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    commandLine(
        listOf(clang.path, "-shared", "-fPIC", "-O2", "-Wall", "-Werror", "-fvisibility=hidden", "-I", jni.path,
            "-Wl,-z,max-page-size=16384", "-o", out.path) + sources.map { it.path } + listOf("-ldl"),
    )
}
// Lint reads the androidTest asset folders too.
tasks.matching {
    it.name == "mergeDebugAndroidTestAssets" || it.name == "generateDebugAndroidTestLintModel" || it.name == "lintAnalyzeDebugAndroidTest"
}.configureEach { dependsOn(segvProbe) }
