package com.phonelauncher.app.ui.controller

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.phonelauncher.engine.controls.InstancePad
import com.phonelauncher.engine.controls.PadSettings
import com.phonelauncher.engine.controls.PadSettingsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Controller screen's settings. With an instance whose own settings are off, edits change the global settings,
 * which are the ones that instance plays with.
 */
@Stable
class ControllerState(
    private val store: PadSettingsStore,
    @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
    @Suppress("OPT_IN_USAGE") private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    // Disk writes outlive the composition scope so closing the panel right after an edit still persists it.
    private val writeScope = CoroutineScope(SupervisorJob() + io)
    var global by mutableStateOf<PadSettings?>(null)
        private set
    /** Null without an instance. */
    var instance by mutableStateOf<InstancePad?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set

    val ownOn: Boolean get() = instance?.own == true
    val shown: PadSettings get() = instance?.takeIf { it.own }?.pad ?: global ?: PadSettings()

    suspend fun load() {
        val (g, i) = withContext(io) { store.global() to store.instance() }
        global = g
        instance = i
        loaded = true
    }

    fun edit(change: (PadSettings) -> PadSettings) {
        val next = change(shown).clamped()
        val own = instance?.takeIf { it.own }
        if (own != null) {
            val value = own.copy(pad = next)
            instance = value
            writeScope.launch { store.setInstance(value) }
        } else {
            global = next
            writeScope.launch { store.setGlobal(next) }
        }
    }

    /** Turning own settings on for the first time starts them from the global ones. */
    fun setOwn(on: Boolean) {
        val current = instance ?: return
        val pad = if (on && current.pad == PadSettings()) global ?: PadSettings() else current.pad
        val value = InstancePad(own = on, pad = pad)
        instance = value
        writeScope.launch { store.setInstance(value) }
    }
}
