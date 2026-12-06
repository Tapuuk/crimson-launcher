package com.phonelauncher.app.controls

import android.content.Context
import android.net.Uri
import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.engine.controls.ControlLayoutLibrary
import com.phonelauncher.engine.controls.GameControls
import com.phonelauncher.engine.controls.LayoutShare
import com.phonelauncher.engine.controls.NewerLayoutException
import com.phonelauncher.engine.controls.SavedLayout
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min

/** The saved controls layouts as files: imported from a picked .json, written out for the share sheet or to a picked file. */
class ControlsLayoutFiles(
    val library: ControlLayoutLibrary,
    private val shareDir: File,
    private val io: CoroutineDispatcher,
    /** The landscape screen in px and its density, which Pojav layouts are placed for. */
    private val screen: () -> Triple<Float, Float, Float>,
    private val open: (Uri) -> InputStream?,
    private val name: (Uri) -> String?,
    private val create: (Uri) -> OutputStream? = { null },
) {
    @Inject constructor(
        library: ControlLayoutLibrary,
        @ShareDir shareDir: File,
        @IoDispatcher io: CoroutineDispatcher,
        @ApplicationContext context: Context,
        files: LocalFiles,
    ) : this(
        library, shareDir, io,
        {
            val m = context.resources.displayMetrics
            Triple(max(m.widthPixels, m.heightPixels).toFloat(), min(m.widthPixels, m.heightPixels).toFloat(), m.density)
        },
        { context.contentResolver.openInputStream(it) },
        { runCatching { files.displayName(it.toString()) }.getOrNull() },
        { context.contentResolver.openOutputStream(it) },
    )

    suspend fun list(): List<SavedLayout> = withContext(io) { library.list() }

    /** Saves the picked file as a new layout. */
    suspend fun import(uri: Uri): LayoutImport = try {
        withContext(io) {
            val text = open(uri)?.let(GameControls::readCapped) ?: return@withContext LayoutImport.NotALayout
            val (w, h, d) = screen()
            LayoutImport.Done(library.import(text, name(uri), w, h, d))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: NewerLayoutException) {
        LayoutImport.NeedsNewerApp
    } catch (e: Exception) {
        LayoutImport.NotALayout
    }

    /** Writes layout [id], or the default layout for null, into the share folder; null when that failed. */
    suspend fun export(id: String?, defaultName: String): File? = guarded {
        withContext(io) {
            val (layout, name) = named(id, defaultName)
            LayoutShare.write(shareDir, layout, name)
        }
    }

    /** Writes layout [id], or the default layout for null, to the file the player picked; false when that failed. */
    suspend fun saveTo(id: String?, defaultName: String, uri: Uri): Boolean = guarded {
        withContext(io) {
            val (layout, name) = named(id, defaultName)
            LayoutShare.writeTo(create(uri) ?: return@withContext null, layout, name)
            true
        }
    } ?: false

    private fun named(id: String?, defaultName: String) =
        library.store(id).load() to (id?.let { i -> library.list().firstOrNull { it.id == i }?.name } ?: defaultName)

    private inline fun <T> guarded(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

sealed interface LayoutImport {
    class Done(val result: ControlLayoutLibrary.Imported) : LayoutImport
    data object NotALayout : LayoutImport
    data object NeedsNewerApp : LayoutImport
}
