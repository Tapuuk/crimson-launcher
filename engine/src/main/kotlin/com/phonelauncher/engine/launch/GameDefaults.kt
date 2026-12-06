package com.phonelauncher.engine.launch

import java.io.File

/**
 * Modpacks ship settings as defaults that a mod copies into place when the game starts, only where the file is
 * missing: YOSBR from `config/yosbr/`, Config Manager from `config/modpack_defaults/`, Default Options from
 * `config/defaultoptions/`. A file the launcher writes
 * first would stop that copy, so the launcher reads and changes the pack's default until the game has its own.
 */
object GameDefaults {
    private val DIRS = listOf("config/yosbr", "config/modpack_defaults", "config/defaultoptions")

    /** [path] in [gameDir], or the pack's default for it while there is none. */
    fun current(gameDir: File, path: String): File? =
        File(gameDir, path).takeIf { it.isFile } ?: DIRS.map { File(gameDir, "$it/$path") }.firstOrNull { it.isFile }
}
