package com.phonelauncher.app.files

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import androidx.annotation.VisibleForTesting
import com.phonelauncher.app.R
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Shows each game's folder in the Files app, so mods, resource packs, saves and screenshots can be
 * moved in and out without all-files access. Only the instances folder is exposed: runtimes and
 * libraries are managed by the launcher and break when edited by hand.
 *
 * Document ids are paths relative to the instances folder; the root's id is [ROOT_DOC].
 */
class GameFilesProvider : DocumentsProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun paths(): LauncherPaths
        fun instances(): InstanceRepository
        fun edits(): ContentEdits

        @AppScope fun scope(): CoroutineScope
    }

    @VisibleForTesting
    internal var testDeps: Deps? = null

    // Providers are created before Application.onCreate, so the graph is looked up on first use.
    private val deps by lazy { testDeps ?: EntryPointAccessors.fromApplication(context!!.applicationContext, Deps::class.java) }
    private val base: File get() = deps.paths().instancesDir
    private val writes by lazy { GameFileWrites(deps.edits(), deps.scope()) }
    private val closeHandler by lazy { Handler(HandlerThread("game-files-close").apply { start() }.looper) }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: ROOT_COLUMNS).apply {
            newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT_ID)
                .add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC)
                .add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name))
                .add(Root.COLUMN_SUMMARY, context!!.getString(R.string.files_root_summary))
                .add(Root.COLUMN_ICON, context!!.applicationInfo.icon)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_AVAILABLE_BYTES, base.usableSpace)
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOC_COLUMNS).apply {
            addFile(this, documentId, fileFor(documentId), names())
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildDocumentUri(authority(context!!), documentId))
        }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val dir = fileFor(parentDocumentId)
        val names = if (parentDocumentId == ROOT_DOC) names() else emptyMap()
        return MatrixCursor(projection ?: DOC_COLUMNS).apply {
            dir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { addFile(this, idFor(it), it, names) }
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(context!!), parentDocumentId))
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = fileFor(parentDocumentId)
        val child = fileFor(documentId)
        return child.path.startsWith(parent.path + File.separator)
    }

    /** The Files app needs this to open straight into a folder from Open folder; without it, it shows Downloads. */
    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path {
        val top = parentDocumentId ?: ROOT_DOC
        val start = fileFor(top)
        val ids = ArrayDeque<String>()
        var file = fileFor(childDocumentId)
        while (file != start) {
            ids.addFirst(idFor(file))
            file = file.parentFile?.takeIf { it == start || it.path.startsWith(start.path + File.separator) }
                ?: throw FileNotFoundException("$childDocumentId is not in $top")
        }
        ids.addFirst(top)
        return DocumentsContract.Path(if (parentDocumentId == null) ROOT_ID else null, ids.toList())
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileFor(documentId)
        if (file.isDirectory) throw FileNotFoundException("$documentId is a folder")
        val parsed = ParcelFileDescriptor.parseMode(mode)
        if (mode == "r") return ParcelFileDescriptor.open(file, parsed)
        val parentId = file.parentFile?.let(::idFor)?.ifEmpty { ROOT_DOC } ?: ROOT_DOC
        return writes.openForWrite(instanceIdFor(file), file, parsed, closeHandler) {
            notifyChildren(parentId)
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = fileFor(parentDocumentId)
        if (parent == base.canonicalFile) throw UnsupportedOperationException("Create games in the launcher")
        val file = writes.change(instanceIdFor(parent)) {
            val file = uniqueChild(parent, safeName(displayName))
            val ok = if (mimeType == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()
            if (!ok) throw IOException("Could not create ${file.name}")
            file
        }
        notifyChildren(idFor(parent))
        return idFor(file)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val file = fileFor(documentId)
        if (file == base.canonicalFile || file.parentFile?.path == base.canonicalPath) throw UnsupportedOperationException("Rename games in the launcher")
        val target = writes.change(instanceIdFor(file)) {
            val target = uniqueChild(file.parentFile!!, safeName(displayName))
            if (!file.renameTo(target)) throw IOException("Could not rename ${file.name}")
            target
        }
        notifyChildren(idFor(file.parentFile!!))
        return idFor(target)
    }

    override fun deleteDocument(documentId: String) {
        val file = fileFor(documentId)
        if (file == base.canonicalFile || file.parentFile?.path == base.canonicalPath) {
            throw UnsupportedOperationException("Delete games in the launcher")
        }
        writes.change(instanceIdFor(file)) {
            if (!file.deleteRecursively()) throw IOException("Could not delete ${file.name}")
        }
        notifyChildren(idFor(file.parentFile!!))
    }

    private fun notifyChildren(parentDocumentId: String) {
        context!!.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(context!!), parentDocumentId), null)
    }

    private fun addFile(cursor: MatrixCursor, id: String, file: File, names: Map<String, String>) {
        if (!file.exists()) throw FileNotFoundException(id)
        val isRoot = id == ROOT_DOC
        val isGame = !isRoot && file.parentFile?.path == base.canonicalPath
        var flags = 0
        if (file.isDirectory) {
            if (!isRoot) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else {
            flags = flags or Document.FLAG_SUPPORTS_WRITE
        }
        if (!isRoot && !isGame) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, when {
                isRoot -> context!!.getString(R.string.app_name)
                isGame -> names[file.name] ?: file.name
                else -> file.name
            })
            .add(Document.COLUMN_MIME_TYPE, mimeOf(file))
            .add(Document.COLUMN_SIZE, if (file.isFile) file.length() else null)
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun names(): Map<String, String> =
        runCatching { runBlocking { deps.instances().instances().first() }.associate { it.id to it.name } }.getOrDefault(emptyMap())

    private fun fileFor(documentId: String): File {
        val root = base.canonicalFile
        if (documentId == ROOT_DOC) return root
        val file = File(root, documentId).canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) throw FileNotFoundException(documentId)
        return file
    }

    private fun idFor(file: File): String = file.canonicalFile.relativeTo(base.canonicalFile).invariantSeparatorsPath

    private fun instanceIdFor(file: File): String = GameFileWrites.instanceOf(idFor(file))

    private fun safeName(name: String): String {
        val clean = name.replace('/', '_').replace('\u0000', '_').trim()
        if (clean.isEmpty() || clean == "." || clean == "..") throw IllegalArgumentException("Bad name: $name")
        return clean
    }

    private fun uniqueChild(dir: File, name: String): File {
        var file = File(dir, name)
        var n = 1
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        while (file.exists()) file = File(dir, "$stem (${n++})$ext")
        return file
    }

    private fun mimeOf(file: File): String {
        if (file.isDirectory) return Document.MIME_TYPE_DIR
        val ext = file.extension.lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (ext == "jar") "application/java-archive" else "application/octet-stream"
    }

    companion object {
        fun authority(context: Context) = "${context.packageName}.documents"

        private const val ROOT_ID = "games"
        const val ROOT_DOC = "."
        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_AVAILABLE_BYTES,
        )
        private val DOC_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
