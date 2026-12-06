package com.phonelauncher.core.model

/**
 * Sinytra Connector runs Fabric mods on Forge 1.20.1. A pack that carries Fabric jars next to it is built to run them
 * through it, so those jars are not for another loader.
 */
object SinytraConnector {
    const val MOD_ID = "connectormod"
    const val MODRINTH_ID = "u58R1TMW"
    const val NAME = "Sinytra Connector"

    fun appliesTo(loader: Loader, minecraft: String): Boolean = loader == Loader.FORGE && minecraft == "1.20.1"

    fun runsFabricModsFor(modLoaders: Set<Loader>): Boolean = Loader.FABRIC in modLoaders || Loader.QUILT in modLoaders

    /** The Modrinth project that provides a mod id the launcher knows, so a pack missing it can be given it. */
    val PROJECTS_BY_MOD_ID: Map<String, String> = mapOf(MOD_ID to MODRINTH_ID)
}
