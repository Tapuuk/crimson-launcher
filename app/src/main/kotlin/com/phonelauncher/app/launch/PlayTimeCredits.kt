package com.phonelauncher.app.launch

import com.phonelauncher.app.domain.playTimeMs
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Adds closed sessions to their instance's play time from the session records, which the game process keeps
 * writing when Android kills the launcher. Each session counts once, whether here or when [LaunchController] sees it end.
 * A session that started with Record game time off counts as zero, whatever the switch says later.
 */
@Singleton
class PlayTimeCredits @Inject constructor(
    private val instances: InstanceRepository,
    private val sessions: SessionStore,
) {
    /** Credits every closed session; an instance with a session still open is followed in [scope] until it closes. */
    suspend fun creditAll(scope: CoroutineScope) {
        for (instance in instances.instances().first()) {
            if (credit(sessions.sessions(instance.id).first())) {
                scope.launch { sessions.sessions(instance.id).first { !credit(it) } }
            }
        }
    }

    /** Credits the closed sessions in [list]; true while any is still open. */
    private suspend fun credit(list: List<SessionSummary>): Boolean {
        for (s in list) {
            val exit = s.exit ?: continue
            val dir = File(s.dirPath)
            val sawGame = (s.stats?.frameCount ?: 0) > 0 || sessions.events(dir).any { it is SessionEvent.FirstFrame }
            val ms = playTimeMs(s.startedAtEpochMs, s.endedAtEpochMs ?: exit.endedAtEpochMs, sawGame)
            instances.addPlayTime(s.instanceId, dir.name, if (s.recordGameTime) ms else 0)
        }
        return list.any { it.exit == null }
    }
}
