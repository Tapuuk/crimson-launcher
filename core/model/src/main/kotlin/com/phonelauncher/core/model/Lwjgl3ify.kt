package com.phonelauncher.core.model

/**
 * lwjgl3ify runs Minecraft 1.7.10 Forge on modern Java and LWJGL 3. With version 2 or newer in mods/,
 * the launcher starts the game from the version JSON inside its jar instead of plain Forge on Java 8.
 */
object Lwjgl3ify {
    const val MOD_ID = "lwjgl3ify"
    const val MODRINTH_ID = "eC4lt4Oy"
    const val MINECRAFT = "1.7.10"
    /** The Java the lwjgl3ify versions in [TESTED_MAJORS] run on, tested on device. */
    const val JAVA = 21
    private val TESTED_MAJORS = 2..3

    /**
     * The Java to run lwjgl3ify [version] on, given the major its version JSON asks for: [JAVA] for the tested
     * versions, which their JSON may set higher, and the JSON's own major for any other.
     */
    fun java(version: String?, requested: Int?): Int =
        if (major(version) in TESTED_MAJORS || requested == null) JAVA else requested

    /** The oldest Java lwjgl3ify [version] runs on: what its JSON asks for, or [java] when that is lower. */
    fun minJava(version: String?, requested: Int?): Int = minOf(java(version, requested), requested ?: JAVA)

    fun appliesTo(instance: Instance): Boolean = instance.loader == Loader.FORGE && instance.minecraftVersion == MINECRAFT

    /** Whether this lwjgl3ify version carries the launch JSON; version 1 needs a launcher patch this launcher does not apply. */
    fun launches(version: String?): Boolean = (major(version) ?: 2) >= 2

    private fun major(version: String?): Int? = version?.let { Regex("""^v?(\d+)""").find(it) }?.groupValues?.get(1)?.toIntOrNull()

    /** Installs lwjgl3ify, or updates [oldFile], an older lwjgl3ify jar, so only one copy stays in mods/. */
    fun fix(oldFile: String? = null): Fix = oldFile?.let { Fix.UpdateMod(it, MODRINTH_ID) } ?: Fix.InstallMod(MODRINTH_ID, MOD_ID)
}

/** Brings an instance's launch profile in line with its mods right before it starts. */
fun interface LaunchPreparer {
    /** Returns the instance as it should launch, after any change to its stored Java version. */
    suspend fun prepare(instance: Instance): Instance
}
