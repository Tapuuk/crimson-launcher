plugins {
    alias(libs.plugins.android.library)
}

val nsbypassDir = rootProject.file("third_party/amethyst/androidnsbypass")

/**
 * The submodule's sources, copied into build/ with the fixes Android 8 needs:
 * - find_branch_label read the BL immediate as unsigned, so a backward branch (Android 8's libdl stubs jump
 *   back to their PLT) resolved ~256 MB away and the process crashed on load;
 * - android_link_namespaces_all_libs only exists from API 28 and is only used for custom Vulkan drivers, so
 *   its absence no longer exits the process.
 * The copy is a task, not configuration-time code, so `clean` in the same build can't delete it before CMake runs.
 */
val patchedSources: File = layout.buildDirectory.dir("patched-nsbypass/cpp").get().asFile

val patchNsbypass = tasks.register("patchNsbypass") {
    val out = patchedSources
    val src = File(nsbypassDir, "src/main/cpp")
    inputs.dir(src)
    outputs.dir(out)
    doLast {
        val fixes = listOf(
            "void* t = ((char*)bl_addr) + (*bl_addr & BL_IM) * 4;" to
                "void* t = ((char*)bl_addr) + (int64_t) ((int32_t) ((*bl_addr & BL_IM) << 6) >> 6) * 4;",
            "return funcs->create_namespace && funcs->link_namespaces && funcs->link_namespaces_all_libs && funcs->get_exported_namespace;" to
                "return funcs->create_namespace && funcs->link_namespaces && funcs->get_exported_namespace;",
            "            !s_linkerFuncs.link_namespaces_all_libs ||\n" to "",
            "    if (is_android_6_or_lower()) return false;\n    return s_linkerFuncs.link_namespaces_all_libs(" to
                "    if (is_android_6_or_lower() || !s_linkerFuncs.link_namespaces_all_libs) return false;\n    return s_linkerFuncs.link_namespaces_all_libs(",
        )
        src.walkTopDown().filter { it.isFile }.forEach { f ->
            val target = File(out, f.relativeTo(src).path)
            var bytes = f.readBytes()
            if (f.name == "nsbypass.c") {
                var text = String(bytes)
                for ((from, to) in fixes) {
                    check(from in text) { "nsbypass.c changed upstream; recheck the Android 8 fixes" }
                    text = text.replace(from, to)
                }
                bytes = text.toByteArray()
            }
            if (!target.isFile || !target.readBytes().contentEquals(bytes)) {
                target.parentFile.mkdirs()
                target.writeBytes(bytes)
            }
        }
    }
}
tasks.matching { "CMake" in it.name || it.name.startsWith("prefab") }.configureEach { dependsOn(patchNsbypass) }

android {
    namespace = "dev.alexytomi.androidnsbypass"
    ndkVersion = "27.3.13750724"

    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++17")
                arguments("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = File(patchedSources, "CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures { prefabPublishing = true }

    prefab {
        create("androidnsbypass") {
            headers = File(patchedSources, "include").path
        }
    }
}
// The engine's ndk-build clean reads this library's prefab package, which points at the built .so, so it must run first.
tasks.matching { it.name == "clean" || it.name.startsWith("externalNativeBuildClean") }.configureEach {
    mustRunAfter(":engine:externalNativeBuildCleanDebug", ":engine:externalNativeBuildCleanRelease")
}
// AGP writes the prefab publication while Gradle configures, before CMake has configured any ABI, so after a clean it
// lists none and ndk-build links the engine against a header-only module. Rewrite it once the ABIs are configured.
tasks.matching { it.name.matches(Regex("prefab(Debug|Release)ConfigurePackage")) }.configureEach {
    dependsOn("generateJsonModel" + name.removePrefix("prefab").removeSuffix("ConfigurePackage"))
    outputs.upToDateWhen { false }
}
