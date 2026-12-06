package com.phonelauncher.app.ui.instance.modpack

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.NoDownloads
import com.phonelauncher.app.R
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.modpack.PackVersion
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Modpack page starts on the newest version that keeps the instance's Minecraft version and loader. */
@RunWith(RobolectricTestRunner::class)
class ModpackPageVersionsTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val compose = createComposeRule()
    private val dispatcher = StandardTestDispatcher()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** Optimization's versions as Modrinth lists them, newest first being for Minecraft 26.3. */
    private val versionsJson = """
        [
          {"id":"v263","project_id":"ddF4bxsz","version_number":"Sodium-26.3-2.5","game_versions":["26.3"],"loaders":["fabric"],"version_type":"release","date_published":"2026-11-11T12:03:00Z","files":[{"url":"https://cdn.modrinth.com/a.mrpack","filename":"a.mrpack"}]},
          {"id":"v12111","project_id":"ddF4bxsz","version_number":"Sodium-1.21.11-6.23","game_versions":["1.21.11"],"loaders":["fabric"],"version_type":"release","date_published":"2026-11-11T12:02:00Z","files":[{"url":"https://cdn.modrinth.com/b.mrpack","filename":"b.mrpack"}]},
          {"id":"v843","project_id":"ddF4bxsz","version_number":"Sodium-1.21.1-8.43","game_versions":["1.21.1"],"loaders":["fabric"],"version_type":"release","date_published":"2026-11-11T12:01:00Z","files":[{"url":"https://cdn.modrinth.com/c.mrpack","filename":"c.mrpack"}]},
          {"id":"v842","project_id":"ddF4bxsz","version_number":"Sodium-1.21.1-8.42","game_versions":["1.21.1"],"loaders":["fabric"],"version_type":"release","date_published":"2026-10-01T09:00:00Z","files":[{"url":"https://cdn.modrinth.com/d.mrpack","filename":"d.mrpack"}]}
        ]
    """.trimIndent()

    private var versionsDown = false
    private lateinit var packs: ManagedPacks

    private suspend fun TestScope.page(installed: String): ModpackViewModel {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (versionsDown) throw java.io.IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(versionsJson.toResponseBody()).build()
        }.build()
        packs = ManagedPacks(w.paths, ModrinthApi(ContentHttp(client, dispatcher)), dispatcher)
        val made = w.instances.create("Optimization", "1.21.1", Loader.FABRIC, "0.19.5", "modrinth:Optimization@x")
        w.instances.update(made.copy(installed = true))
        packs.save(made.id, ManagedPack(ModSource.MODRINTH, "Optimization", "Sodium-1.21.1-8.${installed.removePrefix("v8")}", "ddF4bxsz", installed))
        val vm = ModpackViewModel(made.id, w.instances, packs, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), AndroidLocalFiles(context, dispatcher), w.paths, NoDownloads, dispatcher)
        advanceUntilIdle()
        return vm
    }

    @Test
    fun theNewestVersionForThisMinecraftIsPickedAndTheRestAreApart() = runTest(dispatcher) {
        val s = page(installed = "v842").state.value
        assertEquals("v843", s.picked?.id)
        assertTrue(s.canUpdate)
        assertFalse(s.upToDate)
        assertEquals(listOf("v843", "v842"), s.versions.map { it.id })
        assertEquals(listOf("v263", "v12111"), s.otherVersions.map { it.id })
    }

    @Test
    fun theNewestInstalledIsUpToDateWithNothingToUpdate() = runTest(dispatcher) {
        val s = page(installed = "v843").state.value
        assertTrue(s.upToDate)
        assertEquals("v843", s.picked?.id)
        assertFalse(s.canUpdate)
    }

    @Test
    fun goingBackAVersionIsNoLongerUpToDateBeforeTheListComesBack() = runTest(dispatcher) {
        val vm = page(installed = "v843")
        assertTrue(vm.state.value.upToDate)
        versionsDown = true
        packs.save(vm.instanceId, packs.load(vm.instanceId)!!.copy(version = "Sodium-1.21.1-8.42", versionId = "v842"))
        vm.load()
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.versionsFailed)
        assertFalse(s.upToDate)
        assertEquals("v843", s.picked?.id)
    }

    @Test
    fun pickingAnotherMinecraftVersionStillUpdatesToIt() = runTest(dispatcher) {
        val vm = page(installed = "v843")
        vm.pick(vm.state.value.otherVersions.first())
        vm.askUpdate()
        assertEquals(UpdateTarget.Version(vm.state.value.otherVersions.first()), vm.state.value.confirm)
    }

    private val instance = Instance("i", "Optimization", "1.21.1", Loader.FABRIC, "0.19.5", installed = true, createdAtEpochMs = 0)
    private fun v(id: String, number: String, mc: String, published: String) =
        PackVersion(id, number, number, "release", published, listOf(mc), listOf("fabric"), null)
    private val v263 = v("v263", "Sodium-26.3-2.5", "26.3", "2026-11-11T12:03")
    private val v1201 = v("v1201", "Sodium-1.20.1-13.68", "1.20.1", "2026-11-11T12:00")
    private val v843 = v("v843", "Sodium-1.21.1-8.43", "1.21.1", "2026-11-11T12:01")
    private val v842 = v("v842", "Sodium-1.21.1-8.42", "1.21.1", "2026-10-01T09:00")

    private fun show(start: ModpackPageState) {
        var state by mutableStateOf(start)
        val actions = ModpackPageActions(
            onPick = { state = state.copy(picked = it) },
            onAskUpdate = { state = state.copy(confirm = state.picked?.let(UpdateTarget::Version)) },
            onUpdateFromFile = {}, onBringBack = {}, onConfirm = {}, onDismiss = { state = state.copy(confirm = null) }, onCancel = {}, onSignIn = {},
            onLink = { pasted ->
                links += pasted
                state = if ("modrinth" in pasted) state.copy(confirm = UpdateTarget.Version(v843)) else state.copy(linkProblem = PackLinkProblem.OTHER_PACK)
            },
            onLinkEdited = { state = state.copy(linkProblem = null) },
        )
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ModpackScreen(state, onBack = {}, snackbar = SnackbarHostState(), actions = actions)
            }
        }
    }

    private val links = mutableListOf<String>()

    private fun see(text: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertExists()
    }

    private fun page(installed: PackVersion, picked: PackVersion, upToDate: Boolean) = ModpackPageState(
        loading = false, instance = instance,
        pack = ManagedPack(ModSource.MODRINTH, "Optimization", installed.versionNumber, "ddF4bxsz", installed.id),
        versions = listOf(v843, v842), otherVersions = listOf(v263, v1201), upToDate = upToDate, picked = picked,
    )

    @Test
    fun otherMinecraftVersionsSayWhatTheyChangeAndAskAgainBeforeUpdating() {
        show(page(installed = v842, picked = v843, upToDate = false))
        compose.onNodeWithText("Up to date").assertDoesNotExist()
        see("Other Minecraft versions")
        see("Minecraft 1.21.1 to 26.3: back up worlds first")
        see("Minecraft 1.21.1 to 1.20.1: back up worlds first")
        see(context.getString(R.string.version_confirm_downgrade))

        see("Sodium-26.3-2.5")
        compose.onNodeWithText("Sodium-26.3-2.5").performClick()
        val warning = "Minecraft 1.21.1 to 26.3: back up worlds first"
        val shown = compose.onAllNodesWithText(warning).fetchSemanticsNodes().size
        compose.onNodeWithText("Update", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Update to Sodium-26.3-2.5").assertExists()
        assertEquals("the confirmation repeats the warning", shown + 1, compose.onAllNodesWithText(warning).fetchSemanticsNodes().size)
    }

    @Test
    fun theNewestForThisMinecraftSaysUpToDate() {
        show(page(installed = v843, picked = v843, upToDate = true))
        compose.onNodeWithText("Up to date").assertExists()
        compose.onNodeWithText("No newer version for Minecraft 1.21.1 with Fabric.").assertExists()
        compose.onNodeWithText("Update", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aPastedLinkSaysWhyItCantUpdateOrAsksToUpdate() {
        show(page(installed = v842, picked = v843, upToDate = false))
        compose.onNodeWithContentDescription(context.getString(R.string.export_more)).performClick()
        compose.onNodeWithText("Update from link").performClick()
        compose.onNodeWithText("Link").performTextInput("curseforge://install?addonId=1&fileId=2")
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText(context.getString(R.string.modpack_link_other_pack)).assertExists()

        compose.onNodeWithText("curseforge://install?addonId=1&fileId=2").performTextReplacement("https://modrinth.com/modpack/optimization/version/v843")
        compose.onNodeWithText(context.getString(R.string.modpack_link_other_pack)).assertDoesNotExist()
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Update to Sodium-1.21.1-8.43").assertExists()
        compose.onNodeWithText("Next").assertDoesNotExist()
        assertEquals(listOf("curseforge://install?addonId=1&fileId=2", "https://modrinth.com/modpack/optimization/version/v843"), links)
    }
}
