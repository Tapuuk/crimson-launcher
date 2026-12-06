plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.phonelauncher.diagnostics"
}

val agentJar: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    }
}

abstract class CopyAgentJar : DefaultTask() {
    @get:InputFiles
    abstract val agentJar: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outputDir.get().asFile.resolve("diagnostics")
        target.deleteRecursively()
        target.mkdirs()
        agentJar.singleFile.copyTo(target.resolve("stats-agent.jar"), overwrite = true)
    }
}

val copyAgentJar = tasks.register<CopyAgentJar>("copyAgentJar") {
    agentJar.from(configurations.named("agentJar"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyAgentJar, CopyAgentJar::outputDir)
    }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":engine"))
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    agentJar(project(":diagnostics:agent"))
    testImplementation(project(":diagnostics:agent"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    androidTestImplementation(project(":diagnostics:agent"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
