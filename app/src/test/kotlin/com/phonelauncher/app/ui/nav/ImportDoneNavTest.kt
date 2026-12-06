package com.phonelauncher.app.ui.nav

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Finishing an import returns to the screen it was opened over, through real navigation. */
@RunWith(RobolectricTestRunner::class)
class ImportDoneNavTest {
    @get:Rule val compose = createComposeRule()

    private fun host(start: Any): NavHostController {
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = start) {
                composable<FirstRunRoute> {}
                composable<HomeRoute> {}
                composable<ModpackImportRoute> {}
            }
        }
        return nav
    }

    private fun NavHostController.routes() = currentBackStack.value.filter { it.destination.route != null }

    @Test
    fun aPackOpenedDuringFirstRunReturnsToFirstRun() {
        val nav = host(FirstRunRoute)
        compose.runOnIdle { nav.navigate(ModpackImportRoute("/cache/incoming/pack.mrpack")) }
        compose.waitForIdle()
        compose.runOnIdle { nav.leaveImport() }
        compose.waitForIdle()
        assertEquals(1, nav.routes().size)
        assertTrue(nav.currentDestination!!.hasRoute<FirstRunRoute>())
    }

    @Test
    fun anImportFromHomeReturnsHome() {
        val nav = host(HomeRoute)
        compose.runOnIdle { nav.navigate(ModpackImportRoute()) }
        compose.waitForIdle()
        compose.runOnIdle { nav.leaveImport() }
        compose.waitForIdle()
        assertEquals(1, nav.routes().size)
        assertTrue(nav.currentDestination!!.hasRoute<HomeRoute>())
    }
}
