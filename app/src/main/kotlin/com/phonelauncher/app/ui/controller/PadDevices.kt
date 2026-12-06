package com.phonelauncher.app.ui.controller

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** A connected game controller or joystick. */
data class PadDevice(val id: Int, val name: String)

object PadDevices {
    fun isPad(device: InputDevice?): Boolean {
        if (device == null || device.isVirtual) return false
        val s = device.sources
        return s and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || s and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    }

    fun connected(): List<PadDevice> = InputDevice.getDeviceIds().toList()
        .mapNotNull { id -> InputDevice.getDevice(id)?.takeIf(::isPad)?.let { PadDevice(id, it.name) } }

    /** The connected controllers, updated as they come and go. */
    fun flow(context: Context): Flow<List<PadDevice>> = callbackFlow {
        val input = context.getSystemService(InputManager::class.java)
        trySend(connected())
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { trySend(connected()) }
            override fun onInputDeviceRemoved(deviceId: Int) { trySend(connected()) }
            override fun onInputDeviceChanged(deviceId: Int) { trySend(connected()) }
        }
        input?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        awaitClose { input?.unregisterInputDeviceListener(listener) }
    }.distinctUntilChanged()
}
