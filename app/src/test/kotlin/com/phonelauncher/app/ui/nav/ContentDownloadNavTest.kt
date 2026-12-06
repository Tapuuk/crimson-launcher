package com.phonelauncher.app.ui.nav

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.core.model.ProjectType
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Each content page's Download button opens Browse for that page's kind of content, through real navigation. */
@RunWith(RobolectricTestRunner::class)
class ContentDownloadNavTest {
    @get:Rule val compose = createComposeRule()

    @Serializable data object Start

    @Test
    fun eachContentPageBrowsesItsOwnType() {
        lateinit var nav: NavHostController
        var opened: BrowseRoute? = null
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Start) {
                composable<Start> {}
                composable<BrowseRoute> { opened = it.toRoute() }
            }
        }
        val expected = mapOf(
            ContentKind.MODS to ProjectType.MOD,
            ContentKind.RESOURCE_PACKS to ProjectType.RESOURCEPACK,
            ContentKind.SHADER_PACKS to ProjectType.SHADER,
            ContentKind.DATA_PACKS to ProjectType.DATAPACK,
        )
        for ((kind, type) in expected) {
            compose.runOnIdle { nav.openBrowse("game-1", kind) }
            compose.waitForIdle()
            assertEquals(BrowseRoute("game-1", type), opened)
        }
    }

    @Test
    fun rapidDoubleTapOnlyPushesOneDestination() {
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Start) {
                composable<Start> {}
                composable<AccountsRoute> {}
            }
        }
        compose.runOnIdle {
            nav.safeNavigate(AccountsRoute)
            nav.safeNavigate(AccountsRoute)
        }
        compose.waitForIdle()
        assertEquals(2, nav.currentBackStack.value.count { it.destination.route != null })
        compose.runOnIdle { nav.safePopBackStack() }
        compose.waitForIdle()
        assertEquals(1, nav.currentBackStack.value.count { it.destination.route != null })
    }
}
