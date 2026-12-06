import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
}

val compileSdkVersion = 37
// Compose 1.13 needs 37.1 or later to compile against.
val compileSdkMinorLevel = 2
val minSdkVersion = 26

// A connected test run whose APK fails to install still ends BUILD SUCCESSFUL with no tests run.
abstract class CheckConnectedTestsRan : DefaultTask() {
    @get:Internal
    abstract val results: DirectoryProperty

    @TaskAction
    fun check() {
        val xmls = results.get().asFileTree.matching { include("**/TEST-*.xml") }.files
        val count = Regex("""<testsuite\b[^>]*\btests="(\d+)"""")
        val ran = xmls.sumOf { xml -> count.findAll(xml.readText()).sumOf { it.groupValues[1].toInt() } }
        if (ran == 0) throw GradleException("No instrumented tests ran (${xmls.size} result files in ${results.get()}). Did the APK install?")
        logger.lifecycle("$ran instrumented tests ran")
    }
}

// Lint's Kotlin analysis shares JVM-wide state, so two analyses in one daemon crash each other intermittently.
abstract class LintAnalysisLock : BuildService<BuildServiceParameters.None>

val lintAnalysisLock = gradle.sharedServices.registerIfAbsent("lintAnalysisLock", LintAnalysisLock::class) {
    maxParallelUsages.set(1)
}

subprojects {
    tasks.matching { it.name.startsWith("lintAnalyze") || it.name.startsWith("lintVitalAnalyze") }.configureEach {
        usesService(lintAnalysisLock)
    }
    val checkConnectedTestsRan = tasks.register<CheckConnectedTestsRan>("checkConnectedTestsRan") {
        results.set(layout.buildDirectory.dir("outputs/androidTest-results/connected"))
        val sources = file("src/androidTest")
        onlyIf("the module has instrumented tests") { sources.exists() }
    }
    tasks.matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }.configureEach {
        finalizedBy(checkConnectedTestsRan)
    }
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk {
                version = release(compileSdkVersion) { minorApiLevel = compileSdkMinorLevel }
            }
            defaultConfig {
                minSdk = minSdkVersion
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                consumerProguardFiles("consumer-rules.pro")
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions {
                unitTests.isReturnDefaultValues = true
                unitTests.isIncludeAndroidResources = true
            }
            // The engine ships Amethyst's copies of these next to the bytehook AAR's, and every test APK that pulls in the engine gets both.
            packaging.jniLibs.pickFirsts += listOf("arm64-v8a", "armeabi-v7a").flatMap { abi ->
                listOf("libbytehook.so", "libc++_shared.so", "libshadowhook.so").map { "lib/$abi/$it" }
            }
        }
    }
    pluginManager.withPlugin("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk {
                version = release(compileSdkVersion) { minorApiLevel = compileSdkMinorLevel }
            }
            defaultConfig {
                minSdk = minSdkVersion
                targetSdk = compileSdkVersion
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions {
                unitTests.isReturnDefaultValues = true
                unitTests.isIncludeAndroidResources = true
            }
        }
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}
