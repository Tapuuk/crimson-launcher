package com.phonelauncher.app

import com.phonelauncher.content.nbt.NamedTag
import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import java.io.File

/** A creative world the game generates on load, so quick play has one to open. */
object LiveWorld {
    const val SEED = 20261120L

    /** DataVersion of the 1.20 and 1.21 releases that have quick play. */
    private val DATA_VERSIONS = mapOf("1.20" to 3463, "1.20.1" to 3465, "1.20.4" to 3700, "1.20.6" to 3839, "1.21" to 3953, "1.21.1" to 3955)

    fun supports(minecraftVersion: String) = minecraftVersion in DATA_VERSIONS

    /** Spawn chunks are off so joining doesn't wait on a 21x21 area the emulator is slow to generate. */
    fun write(dir: File, minecraftVersion: String, name: String) {
        val dataVersion = requireNotNull(DATA_VERSIONS[minecraftVersion]) { "no world template for $minecraftVersion" }
        dir.mkdirs()
        fun c(vararg e: Pair<String, Tag>) = Tag.Compound(LinkedHashMap(e.toMap()))
        fun s(v: String) = Tag.Str(v)
        fun dim(type: String, settings: String, biomes: Tag) =
            c("type" to s(type), "generator" to c("type" to s("minecraft:noise"), "settings" to s(settings), "biome_source" to biomes))
        val data = c(
            "DataVersion" to Tag.Int(dataVersion),
            "version" to Tag.Int(19133),
            "Version" to c("Id" to Tag.Int(dataVersion), "Name" to s(minecraftVersion), "Series" to s("main"), "Snapshot" to Tag.Byte(0)),
            "LevelName" to s(name),
            "GameType" to Tag.Int(1),
            "hardcore" to Tag.Byte(0),
            "allowCommands" to Tag.Byte(1),
            "initialized" to Tag.Byte(0),
            "LastPlayed" to Tag.Long(System.currentTimeMillis()),
            "GameRules" to c("spawnChunkRadius" to s("0")),
            "WorldGenSettings" to c(
                "seed" to Tag.Long(SEED),
                "generate_features" to Tag.Byte(1),
                "bonus_chest" to Tag.Byte(0),
                "dimensions" to c(
                    "minecraft:overworld" to dim("minecraft:overworld", "minecraft:overworld", c("type" to s("minecraft:multi_noise"), "preset" to s("minecraft:overworld"))),
                    "minecraft:the_nether" to dim("minecraft:the_nether", "minecraft:nether", c("type" to s("minecraft:multi_noise"), "preset" to s("minecraft:nether"))),
                    "minecraft:the_end" to dim("minecraft:the_end", "minecraft:end", c("type" to s("minecraft:the_end"))),
                ),
            ),
        )
        Nbt.writeFile(NamedTag("", c("Data" to data)), File(dir, "level.dat"), gzip = true)
    }
}
