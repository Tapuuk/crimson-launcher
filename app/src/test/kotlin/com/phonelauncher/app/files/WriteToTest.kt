package com.phonelauncher.app.files

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class WriteToTest {
    @get:Rule val tmp = TemporaryFolder()

    class Docs : DocumentsProvider() {
        val deleted = mutableListOf<String>()
        lateinit var dir: File
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
        override fun queryChildDocuments(parentDocumentId: String?, projection: Array<out String>?, sortOrder: String?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            ParcelFileDescriptor.open(File(dir, documentId).apply { createNewFile() }, ParcelFileDescriptor.parseMode(mode))
        override fun deleteDocument(documentId: String) {
            deleted += documentId
            File(dir, documentId).delete()
        }
    }

    private fun setUp(): Pair<Docs, AndroidLocalFiles> {
        val docs = Robolectric.buildContentProvider(Docs::class.java)
            .create(ProviderInfo().apply { authority = AUTHORITY; exported = true; grantUriPermissions = true; readPermission = android.Manifest.permission.MANAGE_DOCUMENTS; writePermission = android.Manifest.permission.MANAGE_DOCUMENTS })
            .get()
        docs.dir = tmp.newFolder()
        return docs to AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.Unconfined)
    }

    @Test
    fun aWriteThatFailsRemovesTheEmptyDocumentTheUserPicked() = runBlocking {
        val (docs, files) = setUp()
        val uri = DocumentsContract.buildDocumentUri(AUTHORITY, "Pack.mrpack").toString()
        val failed = runCatching { files.writeTo(uri) { out -> out.write(1); throw IOException("No space left on device") } }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(listOf("Pack.mrpack"), docs.deleted)
    }

    @Test
    fun aWriteThatWorksKeepsTheDocument() = runBlocking {
        val (docs, files) = setUp()
        val uri = DocumentsContract.buildDocumentUri(AUTHORITY, "Pack.mrpack").toString()
        files.writeTo(uri) { out -> out.write(byteArrayOf(1, 2, 3)) }
        assertEquals(emptyList<String>(), docs.deleted)
        assertEquals(3L, File(docs.dir, "Pack.mrpack").length())
    }

    private companion object {
        const val AUTHORITY = "test.docs"
    }
}
