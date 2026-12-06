package com.phonelauncher.app.launch

import com.phonelauncher.app.work.RunningInstalls
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Why a content change was refused; [alreadyEditing] when another content change holds the instance's mark. */
class InstanceBusyException(val gameRunning: Boolean, val alreadyEditing: Boolean = false) : IllegalStateException(
    when {
        gameRunning -> "The game is running"
        alreadyEditing -> "Another change is being made"
        else -> "An install is running"
    },
)

/** What holds an instance's lock, so Play can say what it is waiting for. */
enum class EditKind { CONTENT, WORLDS, SERVERS, INSTALL }

/**
 * The one lock per instance on its files. Edits to mods, worlds and servers.dat take it briefly, installs take it
 * for their run, and Play holds it from its checks until the game exits, so none of them overlap.
 */
@Singleton
class ContentEdits @Inject constructor(
    private val launcher: Provider<LaunchController>,
    private val installs: RunningInstalls,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val holders = ConcurrentHashMap<String, EditKind>()

    private fun lockOf(instanceId: String) = locks.getOrPut(instanceId) { Mutex() }

    /** Whether a change, an install or Play holds [instanceId] right now. Only reads; [edit] still decides. */
    fun isHeld(instanceId: String): Boolean = locks[instanceId]?.isLocked == true

    /** Whether the game is open on [instanceId], from this launch or a game process still alive from an earlier one. */
    suspend fun gameRunning(instanceId: String): Boolean = launcher.get().isRunning(instanceId)

    /**
     * Runs a short change with the instance locked. Throws [InstanceBusyException] without running [block] while
     * the game runs, an install runs, or another change holds the lock.
     */
    suspend fun <T> edit(instanceId: String, kind: EditKind = EditKind.CONTENT, block: suspend () -> T): T {
        val lock = lockOf(instanceId)
        if (!lock.tryLock()) throw heldBusy(instanceId)
        return held(instanceId, kind, lock) {
            // Play marks itself running before it waits for this lock, so a launch that started first is seen here.
            if (gameRunning(instanceId)) throw InstanceBusyException(gameRunning = true)
            if (instanceId in installs.runningInstances().first()) throw InstanceBusyException(gameRunning = false)
            block()
        }
    }

    /** Why the lock is held: Play holds it until the game exits, an install for its run, else another change. */
    private suspend fun heldBusy(instanceId: String) = when {
        gameRunning(instanceId) -> InstanceBusyException(gameRunning = true)
        instanceId in installs.runningInstances().first() -> InstanceBusyException(gameRunning = false)
        else -> InstanceBusyException(gameRunning = false, alreadyEditing = true)
    }

    /**
     * Runs an install with the instance locked, after any change in progress. Throws [InstanceBusyException]
     * while the game runs, without waiting for it.
     */
    suspend fun <T> install(instanceId: String, block: suspend () -> T): T {
        if (gameRunning(instanceId)) throw InstanceBusyException(gameRunning = true)
        val lock = lockOf(instanceId)
        lock.lock()
        return held(instanceId, EditKind.INSTALL, lock) {
            if (gameRunning(instanceId)) throw InstanceBusyException(gameRunning = true)
            block()
        }
    }

    /**
     * Holds the instance for a launch, after any change in progress, until [block] returns with the game over.
     * [onWait] gets what holds the lock when Play has to wait for it.
     */
    internal suspend fun <T> holdForGame(instanceId: String, onWait: (EditKind) -> Unit, block: suspend () -> T): T {
        val lock = lockOf(instanceId)
        if (!lock.tryLock()) {
            onWait(holders[instanceId] ?: EditKind.CONTENT)
            lock.lock()
        }
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    private suspend fun <T> held(instanceId: String, kind: EditKind, lock: Mutex, block: suspend () -> T): T {
        holders[instanceId] = kind
        try {
            return block()
        } finally {
            holders.remove(instanceId)
            lock.unlock()
        }
    }
}
