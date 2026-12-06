package com.phonelauncher.app.overlay

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.phonelauncher.app.ui.components.PadEdit
import com.phonelauncher.app.ui.components.PadKeyboard
import com.phonelauncher.app.ui.components.PadKeyboardModel
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.game.PadTextKeyboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The controller keyboard over the game, typing into the game's chat, sign or other text field. */
class ComposePadTextKeyboard(private val settings: SettingsRepository) : PadTextKeyboard {
    override fun open(activity: Activity, output: PadTextKeyboard.Output, onClose: () -> Unit): PadTextKeyboard.Handle {
        val owner = PanelOwner()
        val model = PadKeyboardModel()
        val edit = { e: PadEdit -> apply(e, output, onClose) }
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
            isFocusable = false
            setContent {
                val follow by remember { settings.settings.map { it.followSystem } }.collectAsState(initial = false)
                LauncherTheme(crimson = !follow) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        PadKeyboard(model, edit, Modifier.padding(Space.s), compact = true)
                    }
                }
            }
        }
        return object : PadTextKeyboard.Handle {
            override val view: View = compose

            override fun key(event: KeyEvent) {
                if (event.action != KeyEvent.ACTION_DOWN) return
                model.button(event.keyCode, event.repeatCount)?.let(edit)
            }

            override fun close() {
                owner.destroy()
                compose.disposeComposition()
                recomposer.cancel()
                scope.cancel()
            }
        }
    }

    private fun apply(edit: PadEdit, output: PadTextKeyboard.Output, onClose: () -> Unit) {
        when (edit) {
            is PadEdit.Type -> output.type(edit.text)
            PadEdit.Backspace -> output.backspace()
            PadEdit.Left -> output.cursor(left = true)
            PadEdit.Right -> output.cursor(left = false)
            PadEdit.Enter -> output.enter()
            PadEdit.Done -> {
                output.enter()
                onClose()
            }
            PadEdit.Close -> onClose()
        }
    }
}
