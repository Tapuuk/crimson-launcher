package com.phonelauncher.core.storage

import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.storage.db.StorageJson
import com.phonelauncher.core.storage.db.fixFromJson
import com.phonelauncher.core.storage.db.toJson
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class FixJsonTest {
    private val samples: List<Fix> = listOf(
        Fix.InstallMod("P7dR8mSH", "Fabric API"),
        Fix.InstallMod("123", "JEI", ModSource.LOCAL),
        Fix.UpdateMod("sodium.jar", "AANobbMI"),
        Fix.UpdateMod("local.jar", null),
        Fix.DisableMods(listOf("a.jar", "b.jar")),
        Fix.SwitchRenderer(RendererId.ZINK),
        Fix.SwitchRenderer(null),
        Fix.SwitchGraphicsApi(GraphicsApi.VULKAN),
        Fix.SetHeap(2048),
        Fix.SetRenderDistance(8),
        Fix.SwitchRuntime(21),
        Fix.SafeMode,
        Fix.DisableShaders,
        Fix.DisableResourcePack("Fresh Flower Pots.zip"),
        Fix.DisableDataPack("AllMobHeads.zip", "New World"),
        Fix.DisableDataPack("AllMobHeads.zip"),
        Fix.ResetConfigFile("config/sodium-options.json"),
        Fix.ResetGameOption("guiScale"),
        Fix.Advice("update_drivers", "Update your phone."),
        Fix.ShareSession,
    )

    @Test
    fun everyFixSubtypeRoundTrips() {
        for (fix in samples) assertEquals(fix, fixFromJson(fix.toJson()))
    }

    @Test
    fun samplesCoverEverySubtype() {
        val all = Fix.serializer().descriptor.getElementDescriptor(1).elementNames.toSet()
        val covered = samples.map { StorageJson.parseToJsonElement(it.toJson()).jsonObject.getValue("type").jsonPrimitive.content }
        assertEquals(all, covered.toSet())
    }

    @Test
    fun jsonUsesStableTypeNames() {
        assertTrue(Fix.SetHeap(1024).toJson().contains("\"type\":\"set_heap\""))
        assertEquals(Fix.SafeMode, fixFromJson("""{"type":"safe_mode"}"""))
    }

    @Test
    fun aFixThatNamesCurseForgeIsRefusedSoTheHistoryListSkipsIt() {
        val old = """{"type":"install_mod","projectId":"123","name":"JEI","source":"CURSEFORGE"}"""
        try {
            fixFromJson(old)
            org.junit.Assert.fail("expected the old row to be unreadable")
        } catch (_: kotlinx.serialization.SerializationException) {
        }
    }
}
