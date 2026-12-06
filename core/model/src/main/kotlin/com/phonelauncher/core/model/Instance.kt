package com.phonelauncher.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Loader { VANILLA, FABRIC, QUILT, FORGE, NEOFORGE }

/** Quilt runs Fabric mods; NeoForge for 1.20.1 is a Forge fork and runs Forge mods. */
fun Loader.runsModsFor(modLoaders: Set<Loader>, minecraft: String): Boolean =
    this in modLoaders ||
        (this == Loader.QUILT && Loader.FABRIC in modLoaders) ||
        (this == Loader.NEOFORGE && Loader.FORGE in modLoaders && minecraft == "1.20.1")

@Serializable
data class InstanceSettings(
    val rendererOverride: RendererId? = null,
    val graphicsApiOverride: GraphicsApi? = null,
    val heapMbOverride: Int? = null,
    val extraJvmArgs: List<String> = emptyList(),
    /** Java major version to run instead of the one the version JSON asks for. */
    val runtimeOverride: Int? = null,
    /** The frame rate limit, written to options.txt at launch; null leaves the game's own setting. */
    val maxFps: Int? = null,
    /** The session whose heat hint was dismissed, so it isn't shown again. */
    val heatHintDismissedFor: String? = null,
    /** Prism's auto-join: a world or server the game opens on every launch. */
    val joinOnLaunch: QuickPlay? = null,
    /** -Xms; null uses the global default, else the maximum. */
    val minHeapMbOverride: Int? = null,
    /** The instance's own environment variables, used instead of the global ones when [overridesEnv]. */
    val env: Map<String, String> = emptyMap(),
    /** Share of the screen's pixels per side, 25 to 100; null uses the global default, else the automatic one. */
    val resolutionScalePercent: Int? = null,
    /** The Game tab's Custom preset was picked, so its options stay unlocked even where they equal a preset. */
    val gameSettingsCustom: Boolean = false,
    /** A Graphics choice (its enum name) to write again after the game's first clean exit, which resets it on 26.x. */
    val graphicsReapply: String? = null,
    /** Whether [extraJvmArgs] replace the global Java arguments; null, from older saves, means they do when set. */
    val jvmArgsOverride: Boolean? = null,
    /** Whether [env] replaces the global environment variables; null, from older saves, means it does when set. */
    val envOverride: Boolean? = null,
    /** Id of the saved controls layout the game starts with; null, or one since deleted, uses the default layout. */
    val controlsLayout: String? = null,
    /** The account this instance plays as; null, or an account since signed out, means the default account. */
    val accountId: String? = null,
    /** Prism's instance group on Home; null is ungrouped. */
    val group: String? = null,
    /** When a mod stops the game from starting, turn it off and start again. */
    val turnOffCrashingMods: Boolean = true,
    /** Sustained performance mode for this instance; null uses the global default. */
    val sustainedPerformance: Boolean? = null,
) {
    /** The account to play as: [accountId] while it is still signed in, else [default]. */
    fun playAs(accounts: List<Account>, default: Account?): Account? = accountId?.let { id -> accounts.firstOrNull { it.id == id } } ?: default

    /**
     * The account Play starts as, out of every signed-in account: [accountId] while it is still one of them, else
     * [defaultId]. Play and the Launch as menu's checkmark both use this, so they agree even on an offline player
     * whose offline play is locked.
     */
    fun playingAccountId(accounts: List<Account>, defaultId: String?): String? =
        accountId?.takeIf { id -> accounts.any { it.id == id } } ?: defaultId

    val overridesJvmArgs: Boolean get() = jvmArgsOverride ?: extraJvmArgs.isNotEmpty()
    val overridesEnv: Boolean get() = envOverride ?: env.isNotEmpty()

    /** The instance's Java arguments when it overrides the global ones, else none. */
    val activeJvmArgs: List<String> get() = if (overridesJvmArgs) extraJvmArgs else emptyList()
}

@Serializable
data class Instance(
    val id: String,
    val name: String,
    val minecraftVersion: String,
    val loader: Loader,
    val loaderVersion: String? = null,
    /** From the version JSON's javaVersion.majorVersion, filled at install. */
    val javaMajorVersion: Int? = null,
    val installed: Boolean = false,
    val createdAtEpochMs: Long,
    val lastPlayedEpochMs: Long? = null,
    val settings: InstanceSettings = InstanceSettings(),
    /** Pack this instance came from, if any, as `<source>:<name>@<version>`. */
    val modpackSource: String? = null,
    /** See [InstanceIcon] for the keys. */
    val icon: String = InstanceIcon.DEFAULT,
    /** Material 3 Expressive frame shape for the icon; null uses the loader's default frame. */
    val iconFrame: IconFrame? = null,
    /** Time played, summed over sessions that reached the first frame. */
    val playTimeMs: Long = 0,
)

/** Material 3 Expressive frame shapes selectable per instance. */
@Serializable
enum class IconFrame {
    CLOVER_4,
    COOKIE_4,
    COOKIE_6,
    COOKIE_7,
    COOKIE_9,
    COOKIE_12,
    SUNNY,
    CIRCLE,
    ROUNDED_SQUARE,
}

/** Icon keys, like Prism's: a built-in icon's name, [DEFAULT] for the loader's art, or a [FILE_PREFIX] key for a saved or per-instance image. */
object InstanceIcon {
    const val DEFAULT = "default"
    const val FILE_PREFIX = "file:"
    const val SAVED_PREFIX = "file:saved-"
    const val LIBRARY_DIR = "icons"
    const val FILE_NAME = "instance-icon.png"

    private val SAVED_ID = Regex("[0-9a-f]{16,64}")

    fun isFile(key: String) = key.startsWith(FILE_PREFIX)

    /** Returns the content hash id when [key] points to an image in the shared icon library. */
    fun savedId(key: String): String? =
        key.takeIf { it.startsWith(SAVED_PREFIX) }
            ?.removePrefix(SAVED_PREFIX)
            ?.takeIf { SAVED_ID.matches(it) }

    fun savedKey(id: String): String = SAVED_PREFIX + id
}

@Serializable
data class InstalledMod(
    val fileName: String,
    val enabled: Boolean,
    val sha1: String,
    val sizeBytes: Long,
    val metadata: ModMetadata? = null,
    val verdict: CompatVerdict? = null,
    /** When the file last changed on disk; null when it isn't read from disk. */
    val modifiedEpochMs: Long? = null,
) {
    /** Identifier used by local history: mod ID when known, else the file hash. */
    val modKey: String get() = metadata?.modId ?: metadata?.projectId ?: sha1
}
