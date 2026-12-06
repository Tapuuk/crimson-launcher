package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeInstanceRepository
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PlayTimeCreditsTest {
    private class Sessions : SessionStore {
        val list = MutableStateFlow<List<SessionSummary>>(emptyList())
        override fun sessions(instanceId: String): Flow<List<SessionSummary>> = list.map { l -> l.filter { it.instanceId == instanceId } }
        override suspend fun frames(sessionDir: File) = LongArray(0)
        override suspend fun perf(sessionDir: File) = emptyList<PerfSample>()
        override suspend fun events(sessionDir: File) = emptyList<SessionEvent>()
        override suspend fun stats(sessionDir: File) = error("not used")
        override suspend fun zipForShare(sessionDir: File, redaction: com.phonelauncher.core.model.ShareRedaction) = error("not used")
        override suspend fun applyRetention(maxSessions: Int, maxBytes: Long) = emptyList<File>()
    }

    private fun session(instanceId: String, name: String, minutes: Long, frames: Long, open: Boolean = false) = SessionSummary(
        instanceId = instanceId,
        dirPath = "/sessions/$instanceId/$name",
        startedAtEpochMs = 1_000,
        endedAtEpochMs = if (open) null else 1_000 + minutes * 60_000,
        exit = if (open) null else ExitInfo(null, null, ExitReason.KILLED_BY_SYSTEM, 1_000 + minutes * 60_000),
        renderer = RendererId.MOBILEGLUES,
        stats = if (open) null else SessionStats(minutes * 60_000, frames, 60.0, 16.0, 50.0, 40.0, 0, 20.0, 0, null),
    )

    @Test
    fun sessionsTheLauncherNeverSawEndAreCountedOnceAtStartup() = runTest {
        val repo = FakeInstanceRepository()
        val id = repo.create("A", "1.21.1", Loader.VANILLA, null).id
        val sessions = Sessions()
        sessions.list.value = listOf(session(id, "s1", 30, frames = 1000), session(id, "s2", 5, frames = 0))
        val credits = PlayTimeCredits(repo, sessions)
        credits.creditAll(this)
        credits.creditAll(this)
        assertEquals("only the session that showed the game, once", 30 * 60_000L, repo.get(id)!!.playTimeMs)
    }

    @Test
    fun aSessionTheLauncherAlreadyCountedIsNotCountedAgain() = runTest {
        val repo = FakeInstanceRepository()
        val id = repo.create("A", "1.21.1", Loader.VANILLA, null).id
        repo.addPlayTime(id, "s1", 29 * 60_000L)
        val sessions = Sessions()
        sessions.list.value = listOf(session(id, "s1", 30, frames = 1000))
        PlayTimeCredits(repo, sessions).creditAll(this)
        assertEquals(29 * 60_000L, repo.get(id)!!.playTimeMs)
    }

    @Test
    fun aKilledOrCrashedSessionStillCountsItsTime() = runTest {
        val repo = FakeInstanceRepository()
        val id = repo.create("A", "1.21.1", Loader.VANILLA, null).id
        val sessions = Sessions()
        val crashed = session(id, "crash", 7, frames = 400).let { it.copy(exit = it.exit!!.copy(reason = ExitReason.JAVA_CRASH)) }
        val killed = session(id, "kill", 20, frames = 900).let { it.copy(exit = it.exit!!.copy(reason = ExitReason.NATIVE_CRASH)) }
        sessions.list.value = listOf(crashed, killed)
        PlayTimeCredits(repo, sessions).creditAll(this)
        assertEquals(27 * 60_000L, repo.get(id)!!.playTimeMs)
    }

    @Test
    fun eachSessionCountsByTheRecordGameTimeChoiceItStartedWith() = runTest {
        val repo = FakeInstanceRepository()
        val id = repo.create("A", "1.21.1", Loader.VANILLA, null).id
        val sessions = Sessions()
        val off = session(id, "off", 30, frames = 1000).copy(recordGameTime = false)
        val on = session(id, "on", 20, frames = 1000).copy(recordGameTime = true)
        sessions.list.value = listOf(off, on)
        PlayTimeCredits(repo, sessions).creditAll(this)
        assertEquals("only the session started with recording on", 20 * 60_000L, repo.get(id)!!.playTimeMs)
        PlayTimeCredits(repo, sessions).creditAll(this)
        assertEquals("the zero stays counted", 20 * 60_000L, repo.get(id)!!.playTimeMs)
    }

    @Test
    fun aSessionStillOpenAtStartupCountsWhenItCloses() = runTest {
        val repo = FakeInstanceRepository()
        val id = repo.create("A", "1.21.1", Loader.VANILLA, null).id
        val sessions = Sessions()
        sessions.list.value = listOf(session(id, "s1", 0, frames = 0, open = true))
        PlayTimeCredits(repo, sessions).creditAll(this)
        advanceUntilIdle()
        assertEquals(0L, repo.get(id)!!.playTimeMs)
        sessions.list.value = listOf(session(id, "s1", 12, frames = 500))
        advanceUntilIdle()
        assertEquals(12 * 60_000L, repo.get(id)!!.playTimeMs)
    }
}
