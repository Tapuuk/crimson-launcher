package com.phonelauncher.engine.game

import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.SessionStart
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.Optional

/**
 * Starts diagnostics recording inside the `:game` process, in the session folder the launcher already chose.
 * :diagnostics (or :app) binds it; the engine then records from where the JVM lives, and the launcher only
 * reads the folder afterwards. Unbound, the launcher-side session gets the frames instead.
 */
fun interface GameSessionOpener {
    fun open(sessionDir: File, start: SessionStart): DiagnosticsSession
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface GameProcessEntryPoint {
    fun sessionOpener(): Optional<GameSessionOpener>
    fun gameOverlay(): Optional<GameOverlay>
    fun controllerPanel(): Optional<ControllerPanel>
    fun padTextKeyboard(): Optional<PadTextKeyboard>
}
