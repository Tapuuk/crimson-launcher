package com.phonelauncher.app.files

import android.os.Handler
import android.os.ParcelFileDescriptor
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * The Files app's changes to a game folder, under [ContentEdits] like the launcher's own pages: each one is refused
 * while the game runs, an install runs or another change holds the instance, and Play waits while one is going on.
 */
class GameFileWrites(private val edits: ContentEdits, private val scope: CoroutineScope) {

    /** Runs [block] with [instanceId] held. Throws [InstanceBusyException] without running it when that can't be done. */
    fun <T> change(instanceId: String, block: () -> T): T = runBlocking { edits.edit(instanceId) { block() } }

    /**
     * Opens [file] for writing and holds [instanceId] until the file is closed, so the game can't start while it is
     * being written. Throws [FileNotFoundException] when the instance is busy.
     */
    fun openForWrite(
        instanceId: String,
        file: File,
        mode: Int,
        handler: Handler,
        onClosed: () -> Unit = {},
    ): ParcelFileDescriptor {
        val opened = CompletableDeferred<ParcelFileDescriptor>()
        val closed = CompletableDeferred<Unit>()
        scope.launch(Dispatchers.IO) {
            var wasClosed = false
            try {
                edits.edit(instanceId) {
                    opened.complete(ParcelFileDescriptor.open(file, mode, handler) { closed.complete(Unit) })
                    closed.await()
                    wasClosed = true
                }
            } catch (e: Throwable) {
                opened.completeExceptionally(e)
            }
            if (wasClosed) onClosed()
        }
        return try {
            runBlocking { opened.await() }
        } catch (e: InstanceBusyException) {
            throw FileNotFoundException("${file.name}: ${e.message}")
        }
    }

    companion object {
        /** The game a document belongs to: the first part of its id, which is a path under the instances folder. */
        fun instanceOf(documentId: String): String = documentId.substringBefore('/')
    }
}
