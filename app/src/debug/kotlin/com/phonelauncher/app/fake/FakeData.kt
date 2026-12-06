package com.phonelauncher.app.fake

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GpuInfo
import com.phonelauncher.core.model.GpuVendor
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.VulkanInfo
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

object FakeData {
    const val NOW = 1_763_400_000_000L
    private const val DAY = 86_400_000L

    const val FABRIC_ID = "inst-fabric-1214"
    const val FORGE_PACK_ID = FakeEngine.CRASHING_INSTANCE_ID
    const val FORGE_OLD_ID = "inst-forge-1122"

    val device = DeviceProfile(
        manufacturer = "Google",
        model = "Pixel 8",
        socModel = "Tensor G3",
        hardware = "zuma",
        androidSdk = 35,
        androidRelease = "15",
        buildFingerprint = "google/shiba/shiba:15/AP4A/1234:user/release-keys",
        abis = listOf(Abi.ARM64_V8A),
        is64Bit = true,
        cpuCores = 9,
        cpuMaxFreqKhz = listOf(1_700_000L, 1_700_000L, 1_700_000L, 1_700_000L, 2_370_000L, 2_370_000L, 2_370_000L, 2_370_000L, 2_910_000L),
        totalMemBytes = 8L * 1024 * 1024 * 1024,
        gpu = GpuInfo(GpuVendor.ARM_MALI, "ARM", "Mali-G715", "OpenGL ES 3.2 v1.r44p1", 3, 2),
        vulkan = VulkanInfo(1, 3, 0, "44.1.0", "Mali-G715", listOf(VulkanInfo.EXT_DYNAMIC_RENDERING)),
        thermalHeadroomAvailable = true,
        scannedAtEpochMs = NOW - DAY,
    )

    val instances = listOf(
        Instance(
            id = FABRIC_ID, name = "Fabric 1.21.4", minecraftVersion = "1.21.4", loader = Loader.FABRIC,
            loaderVersion = "0.16.10", javaMajorVersion = 21, installed = true,
            createdAtEpochMs = NOW - 20 * DAY, lastPlayedEpochMs = NOW - DAY / 3, playTimeMs = 25 * 60_000L,
        ),
        Instance(
            id = FORGE_PACK_ID, name = "Big Forge pack", minecraftVersion = "1.20.1", loader = Loader.FORGE,
            loaderVersion = "47.3.0", javaMajorVersion = 17, installed = true,
            createdAtEpochMs = NOW - 12 * DAY, lastPlayedEpochMs = NOW - 2 * DAY, playTimeMs = 23 * 60_000L,
            settings = InstanceSettings(heapMbOverride = 3584), modpackSource = "modrinth:big-forge-pack", icon = "planks",
        ),
        Instance(
            id = FORGE_OLD_ID, name = "Classic 1.12.2", minecraftVersion = "1.12.2", loader = Loader.FORGE,
            loaderVersion = "14.23.5.2860", javaMajorVersion = 8, installed = true,
            createdAtEpochMs = NOW - 5 * DAY, icon = "grass",
        ),
    )

    private fun reason(code: String, level: Level, text: String, source: ReasonSource = ReasonSource.METADATA, args: Map<String, String> = emptyMap()) =
        CompatReason(code, level, source, text, args)

    val works = CompatVerdict(Level.WORKS, listOf(reason("fits_instance", Level.WORKS, "Made for this game version and mod loader.")), emptyList())

    data class CatalogEntry(val project: ModProject, val verdict: CompatVerdict, val deps: List<ModDependency> = emptyList())

    private fun project(id: String, title: String, desc: String, author: String, downloads: Long, loaders: Set<Loader>, versions: List<String>, cats: List<String>) =
        ModProject(ModSource.MODRINTH, id, title.lowercase().replace(' ', '-'), title, desc, author, downloads, null, cats, loaders, versions)

    private val modern = listOf("1.21.4", "1.21.1", "1.20.6", "1.20.1")

    val catalog: List<CatalogEntry> = listOf(
        CatalogEntry(project("AANobbMI", "Sodium", "Makes the game run much faster.", "jellysquid3", 98_000_000, setOf(Loader.FABRIC, Loader.QUILT, Loader.NEOFORGE), modern, listOf("optimization")), works),
        CatalogEntry(project("P7dR8mSH", "Fabric API", "Core library most Fabric mods need.", "modmuss50", 120_000_000, setOf(Loader.FABRIC), modern, listOf("library")), works),
        CatalogEntry(project("gvQqBUqZ", "Lithium", "Speeds up game logic without changing how it plays.", "jellysquid3", 45_000_000, setOf(Loader.FABRIC, Loader.QUILT, Loader.NEOFORGE), modern, listOf("optimization")), works),
        CatalogEntry(
            project("YL57xq9U", "Iris Shaders", "Adds shader packs. Heavy on phones.", "coderbot", 60_000_000, setOf(Loader.FABRIC, Loader.QUILT, Loader.NEOFORGE), modern, listOf("decoration")),
            CompatVerdict(
                Level.RISKY,
                listOf(
                    reason("direct_gl", Level.RISKY, "Uses OpenGL {gl} features your graphics mode may not have.", ReasonSource.DEEP_SCAN, mapOf("gl" to "4.3")),
                    reason("rewrites_rendering", Level.RISKY, "Changes how the game draws, which phones handle less well.", ReasonSource.DEEP_SCAN),
                ),
                listOf(Fix.SwitchRenderer(null)),
            ),
            deps = listOf(ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", name = "Sodium")),
        ),
        CatalogEntry(
            project("H8CaAYZC", "Starlight", "Rewrites the lighting engine for speed.", "Spottedleaf", 12_000_000, setOf(Loader.FABRIC, Loader.FORGE), listOf("1.20.1"), listOf("optimization")),
            CompatVerdict(Level.RISKY, listOf(reason("rules_db_risky", Level.RISKY, "Known to cause problems with some graphics modes.", ReasonSource.RULES_DB)), emptyList()),
        ),
        CatalogEntry(
            project("vulkanmd", "VulkanMod", "Replaces OpenGL with Vulkan.", "xCollateral", 4_000_000, setOf(Loader.FABRIC), modern, listOf("optimization")),
            CompatVerdict(Level.BROKEN, listOf(reason("rules_db_broken", Level.BROKEN, "Doesn't run on phones yet.", ReasonSource.RULES_DB)), emptyList()),
        ),
        CatalogEntry(
            project("jinputct", "Controllable", "Adds gamepad support with desktop input libraries.", "MrCrayfish", 9_000_000, setOf(Loader.FORGE, Loader.FABRIC), modern, listOf("utility")),
            CompatVerdict(Level.BROKEN, listOf(reason("pc_native", Level.BROKEN, "Needs code that only runs on a PC.", ReasonSource.DEEP_SCAN)), listOf(Fix.Advice("use_touch_controls", "Use the built-in touch and gamepad controls instead."))),
        ),
        CatalogEntry(project("mOgUt4GM", "Mod Menu", "Adds a list of your mods to the menu.", "Prospector", 70_000_000, setOf(Loader.FABRIC, Loader.QUILT), modern, listOf("utility")), works),
        CatalogEntry(project("JIEMhMuU", "Just Enough Items", "Look up every item and recipe.", "mezz", 200_000_000, setOf(Loader.FORGE, Loader.NEOFORGE, Loader.FABRIC), modern + "1.12.2", listOf("utility")), works),
        CatalogEntry(project("5ZwdcRci", "ImmediatelyFast", "Speeds up how menus and text are drawn.", "RaphiMC", 20_000_000, setOf(Loader.FABRIC, Loader.NEOFORGE, Loader.FORGE), modern, listOf("optimization")), CompatVerdict.UNKNOWN),
        CatalogEntry(project("embeddium", "Embeddium", "Sodium for Forge.", "embeddedt", 25_000_000, setOf(Loader.FORGE, Loader.NEOFORGE), listOf("1.20.1"), listOf("optimization")), works),
        CatalogEntry(
            project("oculusfg", "Oculus", "Shader packs for Forge.", "Asek3", 15_000_000, setOf(Loader.FORGE), listOf("1.20.1"), listOf("decoration")),
            CompatVerdict(Level.RISKY, listOf(reason("rewrites_rendering", Level.RISKY, "Changes how the game draws, which phones handle less well.", ReasonSource.DEEP_SCAN)), emptyList()),
            deps = listOf(ModDependency(DependencyKind.REQUIRED, projectId = "embeddium", name = "Embeddium")),
        ),
        CatalogEntry(project("optifine1", "OptiFine (old)", "Old speed and visual mod.", "sp614x", 5_000_000, setOf(Loader.FORGE), listOf("1.12.2"), listOf("optimization")), CompatVerdict.UNKNOWN),
        CatalogEntry(project("foamfix12", "FoamFix", "Lowers memory use on 1.12.2.", "asie", 8_000_000, setOf(Loader.FORGE), listOf("1.12.2"), listOf("optimization")), works),
    )

    fun meta(entry: CatalogEntry, gameVersion: String, loader: Loader, version: String = "1.0.0") = ModMetadata(
        source = ModSource.MODRINTH,
        projectId = entry.project.projectId,
        versionId = "${entry.project.projectId}-$version",
        modId = entry.project.slug.replace("-", ""),
        name = entry.project.title,
        version = version,
        loaders = setOf(loader),
        gameVersions = listOf(gameVersion),
        dependencies = entry.deps,
        fileName = "${entry.project.slug}-$version.jar",
        downloadUrl = "https://cdn.modrinth.com/data/${entry.project.projectId}/versions/$version/${entry.project.slug}.jar",
        sha1 = sha1Of(entry.project.projectId + version),
        sizeBytes = 400_000L + entry.project.title.length * 37_000L,
    )

    fun sha1Of(seed: String): String {
        val r = Random(seed.hashCode())
        return (0 until 20).joinToString("") { "%02x".format(r.nextInt(256)) }
    }

    private fun installed(entry: CatalogEntry, instance: Instance, enabled: Boolean = true): InstalledMod {
        val m = meta(entry, instance.minecraftVersion, instance.loader)
        return InstalledMod(m.fileName!!, enabled, m.sha1!!, m.sizeBytes!!, m, entry.verdict)
    }

    fun byId(id: String) = catalog.first { it.project.projectId == id }

    fun installedMods(instance: Instance): List<InstalledMod> = when (instance.id) {
        FABRIC_ID -> listOf("AANobbMI", "P7dR8mSH", "gvQqBUqZ", "mOgUt4GM", "YL57xq9U", "5ZwdcRci").map { installed(byId(it), instance) }
        FORGE_PACK_ID -> forgePack(instance)
        FORGE_OLD_ID -> listOf(installed(byId("JIEMhMuU"), instance), installed(byId("foamfix12"), instance), installed(byId("optifine1"), instance, enabled = false))
        else -> emptyList()
    }

    private val packNames = listOf(
        "Create", "Farmer's Delight", "Waystones", "Biomes O' Plenty", "Supplementaries", "Quark", "Alex's Mobs", "Twilight Forest",
        "Mekanism", "Applied Energistics 2", "Botania", "Tinkers' Construct", "Storage Drawers", "Iron Chests", "Sophisticated Backpacks",
        "Xaero's Minimap", "Jade", "AppleSkin", "Clumps", "FerriteCore", "ModernFix", "Curios API", "Patchouli", "Architectury API",
        "Cloth Config", "Balm", "Collective", "Corail Tombstone", "Macaw's Bridges", "Macaw's Doors", "Chipped", "Comforts",
        "Croptopia", "Decorative Blocks", "Ender Chests", "Fast Leaf Decay", "Inventory HUD", "Mouse Tweaks", "Nature's Compass",
        "Polymorph", "Simple Voice Chat", "Snow Real Magic", "Torchmaster", "Trash Cans", "YUNG's Better Caves", "YUNG's Better Mineshafts",
        "Kotlin for Forge", "GeckoLib",
    )

    private fun forgePack(instance: Instance): List<InstalledMod> {
        val named = listOf("JIEMhMuU", "embeddium", "oculusfg", "H8CaAYZC").map { installed(byId(it), instance) }
        val rest = packNames.mapIndexed { i, name ->
            val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            val verdict = when (i) {
                7 -> CompatVerdict(Level.RISKY, listOf(reason("heavy_mod", Level.RISKY, "A big mod that needs a lot of memory.", ReasonSource.DEEP_SCAN)), emptyList())
                12 -> CompatVerdict.UNKNOWN
                else -> works
            }
            val meta = ModMetadata(
                source = ModSource.MODRINTH, projectId = "pack$i", modId = slug.replace("-", ""), name = name, version = "1.${i % 7}.${i % 3}",
                loaders = setOf(Loader.FORGE), gameVersions = listOf("1.20.1"), fileName = "$slug-1.20.1.jar", sha1 = sha1Of(slug), sizeBytes = 200_000L + i * 53_000L,
            )
            InstalledMod(meta.fileName!!, enabled = true, sha1 = meta.sha1!!, sizeBytes = meta.sizeBytes!!, metadata = meta, verdict = verdict)
        }
        return named + rest
    }
}
