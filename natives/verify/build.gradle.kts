plugins {
    id("com.android.application")
}

/** The repacked AARs the app ships. Their arm64 jni libraries go into the APK's lib/ folder; LWJGL natives go into assets because both versions share file names. */
val aars = fileTree("../aar") { include("*.aar") }

val stageLibs = tasks.register<Sync>("stageLibs") {
    aars.filter { !it.name.startsWith("lwjgl-") }.forEach { aar ->
        from(zipTree(aar)) { include("jni/arm64-v8a/*.so"); eachFile { path = "arm64-v8a/$name" } }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("staged/jniLibs"))
}
val stageAssets = tasks.register<Sync>("stageAssets") {
    aars.filter { it.name.startsWith("lwjgl-") }.forEach { aar ->
        from(zipTree(aar)) { include("assets/components/*/arm64-v8a/*.so"); eachFile { path = path.removePrefix("assets/components/") } }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("staged/assets"))
}

android {
    namespace = "com.phonelauncher.nativesverify"
    compileSdk = 37
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.phonelauncher.nativesverify" + (findProperty("appIdSuffix") as String? ?: ".r")
        minSdk = 26
        // 28 keeps exec of files under the app's data dir allowed, so the test can run a runtime's bin/java directly.
        targetSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        // c++_shared puts libc++_shared.so in the APK, where Java 25's libjvm.so finds it, as in the app.
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DANDROID_STL=c++_shared") } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    sourceSets {
        getByName("main") {
            jniLibs.directories += layout.buildDirectory.dir("staged/jniLibs").get().asFile.path
            assets.directories += layout.buildDirectory.dir("staged/assets").get().asFile.path
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
    }
    androidResources { noCompress += "so" }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

tasks.named("preBuild") { dependsOn(stageLibs, stageAssets) }

dependencies {
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("junit:junit:4.13.2")
}
