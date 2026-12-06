package com.phonelauncher.app.update

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class UpdateUi(
    val state: UpdateState = UpdateState.Idle,
    val banner: Boolean = false,
    val enabled: Boolean = false,
    val checking: Boolean = false,
)

@HiltViewModel
class UpdateViewModel @Inject constructor(private val updates: UpdateManager) : ViewModel() {
    val ui: StateFlow<UpdateUi> = combine(updates.state, updates.dismissed, updates.checking, ::ui)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ui(updates.state.value, updates.dismissed.value, updates.checking.value))

    private fun ui(state: UpdateState, dismissed: Int, checking: Boolean): UpdateUi {
        val update = state.update
        return UpdateUi(state, banner = update != null && update.versionCode > dismissed, enabled = updates.enabled, checking = checking)
    }

    fun check() = updates.checkNow()
    fun checkOnSettings() = updates.checkOnSettings()
    fun update() = updates.start()
    fun dismiss() = updates.dismiss()
    fun resume() = updates.resume()
    fun permissionIntent(): Intent = updates.permissionIntent()
    fun confirmIntent(): Intent? = updates.confirmIntent()
}
