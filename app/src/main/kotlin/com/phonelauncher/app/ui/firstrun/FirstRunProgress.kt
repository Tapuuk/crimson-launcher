package com.phonelauncher.app.ui.firstrun

import android.content.Context
import com.phonelauncher.core.model.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** The first-run step the user reached, so leaving the app mid-way doesn't start first run over. */
@Singleton
class FirstRunProgress private constructor(fileOf: () -> File, private val io: CoroutineDispatcher) {
    internal constructor(file: File, io: CoroutineDispatcher) : this({ file }, io)

    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher) :
        this({ File(context.filesDir, "first-run-step") }, io)

    private val file by lazy(fileOf)

    suspend fun load(): Int = withContext(io) {
        try {
            if (file.isFile) file.readText().trim().toIntOrNull()?.coerceIn(0, LAST_STEP) ?: 0 else 0
        } catch (e: IOException) {
            0
        }
    }

    suspend fun save(step: Int) = withContext(io) {
        try {
            file.writeText(step.toString())
        } catch (e: IOException) {
            // Only costs a repeated step on the next start.
        }
    }

    suspend fun clear() = withContext(io) { file.delete() }

    companion object {
        const val LAST_STEP = 1
    }
}
