package com.phonelauncher.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.ui.components.SkinTextures
import com.phonelauncher.app.ui.home.HomeActions
import com.phonelauncher.app.ui.home.HomeScreen
import com.phonelauncher.app.ui.home.HomeUiState
import com.phonelauncher.app.ui.settings.SettingsLinks
import com.phonelauncher.app.ui.settings.SettingsRoute
import com.phonelauncher.app.ui.settings.SettingsViewModel
import com.phonelauncher.app.ui.settings.accounts.AccountsRoute
import com.phonelauncher.app.ui.settings.accounts.AccountsViewModel
import com.phonelauncher.app.ui.settings.java.JavaRoute
import com.phonelauncher.app.ui.settings.java.JavaViewModel
import com.phonelauncher.app.ui.settings.skins.SkinsRoute
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.app.ui.settings.skins.SkinsViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class SettingsPagesTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val w by lazy { FakeWorld(tmp.root, scope, Dispatchers.IO) }

    @After fun tearDown() = scope.cancel()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true, content = content) }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitUntil(check: () -> Boolean) = compose.waitUntil(10_000, check)

    private fun scrollToAndClick(text: String) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private fun names() = runBlocking { w.accounts.accounts.first().map { it.username } }

    @Test fun accountsPageReordersSetsDefaultAndRemoves() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        runBlocking { w.accounts.createOffline("Alex_1") }
        val vm = AccountsViewModel(w.accounts, SkinLibrary(w.paths, Dispatchers.IO), ApplicationProvider.getApplicationContext())
        show { AccountsRoute(vm, onBack = {}, onAddMicrosoft = {}, onSkins = {}) }
        waitFor("Alex_1")
        compose.onNodeWithContentDescription("Reorder Alex_1", useUnmergedTree = true).performTouchInput { swipe(center, center - Offset(0f, 600f), 400) }
        waitUntil { names() == listOf("Alex_1", "Steve_Builds") }

        val row = compose.onNode(hasText("Alex_1") and hasClickAction()).fetchSemanticsNode()
        compose.runOnUiThread { row.config[SemanticsActions.CustomActions].single { it.label == "Move down" }.action() }
        waitUntil { names() == listOf("Steve_Builds", "Alex_1") }

        compose.onNodeWithContentDescription("More for Alex_1").performClick()
        compose.onNodeWithText("Set default").performClick()
        waitUntil { w.accounts.active.value?.username == "Alex_1" }

        compose.onNodeWithContentDescription("More for Alex_1").performClick()
        assertTrue("the last account can't move down", compose.onAllNodes(hasText("Move down")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Move up").performClick()
        waitUntil { names() == listOf("Alex_1", "Steve_Builds") }

        compose.onNodeWithContentDescription("More for Alex_1").performClick()
        compose.onNodeWithText("Remove Alex_1").performClick()
        compose.onNodeWithText("Remove").performClick()
        waitUntil { names() == listOf("Steve_Builds") }
    }

    @Test fun offlineIsHiddenUntilUnlocked() {
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        val vm = AccountsViewModel(w.accounts, SkinLibrary(w.paths, Dispatchers.IO), ApplicationProvider.getApplicationContext())
        show { AccountsRoute(vm, onBack = {}, onAddMicrosoft = {}, onSkins = {}) }
        waitFor("Add Microsoft")
        assertTrue(compose.onAllNodes(hasContentDescription("Add account")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("Add offline")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun javaPageListsSizesRemovesAndDownloads() {
        val vm = JavaViewModel(w.engine, w.instances, Dispatchers.IO)
        show { JavaRoute(vm, onBack = {}) }
        waitFor("Java 21")
        waitFor("Java 25")
        compose.onNodeWithContentDescription("Remove Java 8").performClick()
        compose.onNodeWithText("Remove").performClick()
        waitFor("Removed Java 8")
        assertEquals(listOf(17, 21), w.engine.runtimes().map { it.majorVersion })
        compose.onNodeWithContentDescription("Download Java 25").performClick()
        waitUntil { w.engine.runtimes().any { it.majorVersion == 25 } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Remove Java 25")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun skinsPagePicksModelAndCape() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val id = w.accounts.active.value!!.id
        val textures = SkinTextures(OkHttpClient(), w.paths, SkinLibrary(w.paths, Dispatchers.IO), Dispatchers.IO)
        val vm = SkinsViewModel(id, w.accounts, textures, ApplicationProvider.getApplicationContext(), Dispatchers.IO)
        show { SkinsRoute(vm, onBack = {}) }
        waitFor("Vanilla")
        compose.onNodeWithText("Vanilla").performClick()
        waitUntil { runBlocking { w.accounts.skins(id).activeCapeId } == "cape-vanilla" }
        compose.onNodeWithText("No cape").performClick()
        waitUntil { runBlocking { w.accounts.skins(id).activeCapeId } == null }
    }

    @Test fun homeAvatarMenuPicksAnAccountAndLinksToManage() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val offline = runBlocking { w.accounts.createOffline("Alex_1") }
        val list = runBlocking { w.accounts.accounts.first() }
        val steve = list.first { it.username == "Steve_Builds" }
        var picked: String? = null
        var managed = false
        show {
            HomeScreen(
                HomeUiState(loading = false, account = steve, accounts = list),
                HomeActions({}, {}, {}, {}, {}, onManageAccounts = { managed = true }),
                onSelect = {}, onPlay = {}, onPickAccount = { picked = it },
            )
        }
        compose.onNodeWithContentDescription("Accounts, signed in as Steve_Builds").performClick()
        waitFor("Manage accounts")
        compose.onNodeWithText("Alex_1").performClick()
        assertEquals(offline.id, picked)
        compose.onNodeWithContentDescription("Accounts, signed in as Steve_Builds").performClick()
        compose.onNodeWithText("Manage accounts").performClick()
        assertTrue(managed)
    }

    @Test fun settingsLinksOpenPages() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        var opened = ""
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, Dispatchers.IO)
        show {
            SettingsRoute(
                vm, onBack = {}, onAddAccount = {}, onLicenses = {},
                links = SettingsLinks(onManageAccounts = { opened += "accounts " }, onJava = { opened += "java" }),
            )
        }
        waitFor("Steve_Builds")
        compose.onNodeWithText("Manage accounts").performClick()
        scrollToAndClick("Java runtimes")
        assertEquals("accounts java", opened)
    }

    @Test fun launcherLogEntryOpensWithoutAnInstance() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        var opened = false
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, Dispatchers.IO)
        show { SettingsRoute(vm, onBack = {}, onAddAccount = {}, onLicenses = {}, onLauncherLog = { opened = true }) }
        waitFor("Steve_Builds")
        scrollToAndClick("Launcher log")
        assertTrue(opened)
    }
}
