package com.phonelauncher.app.ui.controller

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.engine.controls.PadSettingsStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext

@HiltViewModel(assistedFactory = ControllerViewModel.Factory::class)
class ControllerViewModel @AssistedInject constructor(
    @Assisted val instanceId: String?,
    paths: LauncherPaths,
    @param:ApplicationContext context: Context,
) : ViewModel() {
    val store = PadSettingsStore.inFiles({ context.filesDir }, { instanceId?.let(paths::gameDir) })

    @AssistedFactory
    interface Factory {
        fun create(instanceId: String?): ControllerViewModel
    }
}

@Composable
fun ControllerRoute(vm: ControllerViewModel, onBack: () -> Unit) {
    ControllerScreen(vm.store, instanceScoped = vm.instanceId != null, onBack = onBack)
}
