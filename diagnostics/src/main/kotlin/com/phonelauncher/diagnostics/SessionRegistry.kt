package com.phonelauncher.diagnostics

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Sessions being recorded right now, and a signal per instance whenever its session list changes. */
@Singleton
class SessionRegistry @Inject constructor() {
    private val active = ConcurrentHashMap.newKeySet<String>()
    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits an instance id whenever a session of that instance starts, ends or is deleted. */
    val changes: SharedFlow<String> = _changes

    fun started(instanceId: String, dir: File) {
        active += dir.absolutePath
        _changes.tryEmit(instanceId)
    }

    fun ended(instanceId: String, dir: File) {
        active -= dir.absolutePath
        _changes.tryEmit(instanceId)
    }

    fun changed(instanceId: String) {
        _changes.tryEmit(instanceId)
    }

    fun isActive(dir: File): Boolean = dir.absolutePath in active
}
