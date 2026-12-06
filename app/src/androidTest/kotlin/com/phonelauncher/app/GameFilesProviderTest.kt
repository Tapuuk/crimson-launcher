package com.phonelauncher.app

import android.content.Context
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException

@RunWith(AndroidJUnit4::class)
class GameFilesProviderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val authority get() = "${context.packageName}.documents"
    private lateinit var instanceId: String

    @Before fun setUp() = runBlocking {
        graph.startup().awaitFolders()
        instanceId = graph.instances().create("Files app test", "1.21.1", Loader.VANILLA, null).id
        graph.paths().gameDir(instanceId).resolve("mods").apply { mkdirs() }.resolve("a.jar").writeText("jar")
    }

    @After fun tearDown() = runBlocking { graph.instances().delete(instanceId) }

    private fun children(docId: String): Map<String, String> {
        val uri = DocumentsContract.buildChildDocumentsUri(authority, docId)
        return context.contentResolver.query(uri, null, null, null, null)!!.use { c ->
            buildMap {
                while (c.moveToNext()) put(c.getString(c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)), c.getString(c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)))
            }
        }
    }

    @Test fun gamesShowUnderTheirNamesWithTheirFiles() {
        val roots = context.contentResolver.query(DocumentsContract.buildRootsUri(authority), null, null, null, null)!!
        roots.use { assertTrue(it.moveToFirst()) }

        assertEquals("Files app test", children(".")[instanceId])
        assertEquals("mods", children(instanceId)["$instanceId/mods"])
        assertEquals("a.jar", children("$instanceId/mods")["$instanceId/mods/a.jar"])
    }

    @Test fun filesCanBeAddedButGamesCanNotBeDeletedFromOutside() {
        val mods = DocumentsContract.buildDocumentUri(authority, "$instanceId/mods")
        val created = DocumentsContract.createDocument(context.contentResolver, mods, "application/java-archive", "b.jar")
        assertNotNull(created)
        context.contentResolver.openOutputStream(created!!)!!.use { it.write("more".toByteArray()) }
        assertEquals("more", graph.paths().gameDir(instanceId).resolve("mods/b.jar").readText())

        val game = DocumentsContract.buildDocumentUri(authority, instanceId)
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, game) }
        assertTrue(graph.paths().gameDir(instanceId).isDirectory)
    }

    @Test fun aFolderIsFoundFromTheRootSoTheFilesAppCanOpenIt() {
        val client = context.contentResolver.acquireContentProviderClient(authority)!!
        val path = client.use { (it.localContentProvider as DocumentsProvider).findDocumentPath(null, "$instanceId/mods") }
        assertEquals("games", path.rootId)
        assertEquals(listOf(".", instanceId, "$instanceId/mods"), path.path)
    }

    @Test fun filesCanNotChangeWhileTheGameIsHeld() = runBlocking {
        val mods = DocumentsContract.buildDocumentUri(authority, "$instanceId/mods")
        val jar = DocumentsContract.buildDocumentUri(authority, "$instanceId/mods/a.jar")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val edit = launch(Dispatchers.IO) { graph.contentEdits().edit(instanceId) { held.complete(Unit); release.await() } }
        held.await()

        assertNotNull(runCatching { DocumentsContract.createDocument(context.contentResolver, mods, "application/java-archive", "c.jar") }.exceptionOrNull())
        assertNotNull(runCatching { context.contentResolver.openOutputStream(jar)!!.close() }.exceptionOrNull())
        assertNotNull(runCatching { DocumentsContract.deleteDocument(context.contentResolver, jar) }.exceptionOrNull())
        assertEquals("jar", graph.paths().gameDir(instanceId).resolve("mods/a.jar").readText())
        assertFalse(graph.paths().gameDir(instanceId).resolve("mods/c.jar").exists())

        release.complete(Unit)
        edit.join()
        context.contentResolver.openOutputStream(jar)!!.use { it.write("new".toByteArray()) }
        assertEquals("new", graph.paths().gameDir(instanceId).resolve("mods/a.jar").readText())
        assertTrue(DocumentsContract.deleteDocument(context.contentResolver, jar))
    }

    @Test fun idsCanNotLeaveTheGamesFolder() {
        for (id in listOf("..", "$instanceId/../../libraries", "../../shared_prefs")) {
            val uri = DocumentsContract.buildDocumentUri(authority, id)
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { assertFalse(id, it.moveToFirst()) }
            } catch (e: FileNotFoundException) {
            } catch (e: IllegalArgumentException) {
            } catch (e: SecurityException) {
                fail("$id: $e")
            }
        }
    }
}
