package com.phonelauncher.app.ui.logs

import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.log.LauncherLogFiles
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class LauncherLogUi(val loading: Boolean = true, val lines: List<LogLine> = emptyList())

/** The launcher's own log, as the second source of the Logs page; copy, share and upload go through the same scrubbing as the game log. */
@HiltViewModel
class LauncherLogViewModel @Inject constructor(
    instances: InstanceRepository,
    private val files: LauncherLogFiles,
    export: LogExport,
    uploader: LogUploader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : LogPageViewModel("", instances, export, uploader) {
    /** Re-reads the files only when [LauncherLogFiles.version] changes, and only while the page is shown. */
    val state: StateFlow<LauncherLogUi> = flow {
        var seen = -1L
        while (true) {
            val v = files.version()
            if (v != seen) {
                seen = v
                emit(LauncherLogUi(loading = false, lines = LogLevels.lines(files.lines().takeLast(MAX_LINES))))
            }
            delay(POLL_MS)
        }
    }.flowOn(io).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LauncherLogUi())

    private suspend fun currentLines(): List<LogLine> {
        val current = state.value
        if (!current.loading) return current.lines
        return withContext(io) { LogLevels.lines(files.lines().takeLast(MAX_LINES)) }
    }

    fun copy() = copyLines(::currentLines)

    fun share() = shareLines(SHARE_NAME, ::currentLines)

    override suspend fun uploadLines() = currentLines()

    private companion object {
        const val SHARE_NAME = "launcher.log"
        const val POLL_MS = 1000L
        const val MAX_LINES = 20_000
    }
}
