package com.phonelauncher.app.overlay

import android.app.Activity
import android.view.View
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.FocusScreen
import com.phonelauncher.app.ui.controller.ControllerScreen
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.controls.PadSettingsStore
import com.phonelauncher.engine.game.ControllerPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * The Controller screen inside the game window. GameActivity is a plain Activity, so the panel brings its own
 * lifecycle, saved state, view models and back stack, and ends them when the game closes the panel.
 */
class ComposeControllerPanel(private val settings: SettingsRepository) : ControllerPanel {
    override fun open(activity: Activity, instanceId: String, gameDir: File, onClose: () -> Unit): ControllerPanel.Handle {
        val owner = PanelOwner()
        val store = PadSettingsStore.inFiles(activity.filesDir, gameDir)
        // Compose would build its recomposer from the window's root view, which has no lifecycle in this plain Activity.
        val scope = CoroutineScope(AndroidUiDispatcher.CurrentThread)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val compose = ComposeView(activity).apply {
            setParentCompositionContext(recomposer)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeOnBackPressedDispatcherOwner(owner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            isFocusable = true
            setContent {
                val follow by remember { settings.settings.map { it.followSystem } }.collectAsState(initial = false)
                LauncherTheme(crimson = !follow) {
                    FocusRingHost {
                        FocusScreen(active = true) {
                            ControllerScreen(store, instanceScoped = true, onBack = onClose)
                        }
                    }
                }
            }
        }
        return object : ControllerPanel.Handle {
            override val view: View = compose

            override fun back(): Boolean {
                val back = owner.onBackPressedDispatcher
                if (!back.hasEnabledCallbacks()) return false
                back.onBackPressed()
                return true
            }

            override fun close() {
                owner.destroy()
                compose.disposeComposition()
                recomposer.cancel()
                scope.cancel()
            }
        }
    }
}

/** Lifecycle, saved state, view models and back stack for Compose shown in the game's plain Activity. */
internal class PanelOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    override val onBackPressedDispatcher = OnBackPressedDispatcher()

    init {
        saved.performAttach()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
