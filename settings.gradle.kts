pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "CrimsonLauncher"

// The engine builds from third_party/amethyst and its nested submodules, so a clone without them is filled in here.
run {
    val needed = listOf("third_party/amethyst/app_pojavlauncher/libs/angle-release.aar", "third_party/amethyst/androidnsbypass/src/main/cpp")
    fun missing() = needed.filterNot { file(it).exists() }
    if (missing().isEmpty()) return@run
    val command = listOf("git", "submodule", "update", "--init", "--recursive")
    logger.lifecycle("Submodules missing (${missing().joinToString()}), running: ${command.joinToString(" ")}")
    val exit = runCatching { ProcessBuilder(command).directory(rootDir).inheritIO().start().waitFor() }.getOrDefault(-1)
    if (exit != 0 || missing().isNotEmpty()) {
        throw GradleException("Submodules are missing: ${missing().joinToString()}. Run: git submodule update --init --recursive")
    }
}

include(
    ":app",
    ":core:model",
    ":core:storage",
    ":core:net",
    ":engine",
    ":engine:androidnsbypass",
    ":device",
    ":autosetup",
    ":content",
    ":auth",
    ":compat",
    ":diagnostics",
    ":diagnostics:agent",
    ":crashdoctor",
)
