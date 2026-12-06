package com.phonelauncher.app.ui.settings.skins

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.PlayerSkin
import com.phonelauncher.core.model.SkinVariant
import com.phonelauncher.core.model.isSkinPng
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class LibrarySkin(val id: String, val variant: SkinVariant, val lastUsedAtEpochMs: Long, val name: String? = null)

/**
 * Skins the player has used, kept on the phone so they can switch back, and the skin each offline player shows in
 * the launcher. Files are named by their SHA-256, so the same skin is kept once.
 */
@Singleton
class SkinLibrary internal constructor(
    private val dir: File,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
) {
    @Inject
    constructor(paths: LauncherPaths, @IoDispatcher io: CoroutineDispatcher) : this(File(paths.root, "skins"), io, System::currentTimeMillis)

    @Serializable
    private data class Index(val skins: List<LibrarySkin> = emptyList(), val offline: Map<String, String> = emptyMap())

    private val mutex = Mutex()
    private val index = MutableStateFlow<Index?>(null)
    /** The library file was there but couldn't be read, so [index] holds a stand-in that must never be saved over it. */
    @Volatile private var readFailed = false
    private val indexFile get() = File(dir, "library.json")

    /** Newest first. */
    val skins: Flow<List<LibrarySkin>> = loaded().map { it.skins.sortedByDescending(LibrarySkin::lastUsedAtEpochMs) }

    /** Library skin id by offline account id. */
    val offlineSkins: Flow<Map<String, String>> = loaded().map { it.offline }

    fun file(id: String): File = File(dir, "$id.png")

    /**
     * Keeps [png] (or marks it used again) with [variant]; a null [name] keeps the name it had. Throws
     * IllegalArgumentException when it isn't a skin.
     */
    suspend fun add(png: ByteArray, variant: SkinVariant, name: String? = null): LibrarySkin {
        require(isSkinPng(png)) { "Not a skin" }
        val id = MessageDigest.getInstance("SHA-256").digest(png).joinToString("") { "%02x".format(it) }.take(32)
        var skin = LibrarySkin(id, variant, now(), clean(name))
        edit { current ->
            if (skin.name == null) skin = skin.copy(name = current.skins.firstOrNull { it.id == id }?.name)
            skin = skin.copy(name = unique(skin.name, id, current.skins))
            withContext(io) {
                val f = file(id)
                if (!f.isFile) {
                    dir.mkdirs()
                    val tmp = File(dir, "$id.tmp")
                    tmp.writeBytes(png)
                    if (!tmp.renameTo(f)) throw IOException("Could not save the skin")
                }
            }
            val kept = listOf(skin) + current.skins.filter { it.id != id }
            val (keep, drop) = kept.withIndex().partition { (i, s) -> i < MAX_SKINS || s.id in current.offline.values }
            withContext(io) { drop.forEach { file(it.value.id).delete() } }
            current.copy(skins = keep.map { it.value })
        }
        return skin
    }

    suspend fun bytes(id: String): ByteArray = withContext(io) { file(id).readBytes() }

    /** Also takes the skin off any offline player showing it. */
    suspend fun remove(id: String) = edit { current ->
        withContext(io) { file(id).delete() }
        current.copy(skins = current.skins.filter { it.id != id }, offline = current.offline.filterValues { it != id })
    }

    /** A blank [name] takes the name away. */
    suspend fun rename(id: String, name: String) = edit { current ->
        current.copy(skins = current.skins.map { if (it.id == id) it.copy(name = unique(clean(name), id, current.skins)) else it })
    }

    /** The skin [accountId] shows, for old versions that draw it in game; null when the player has none. */
    suspend fun offlineSkin(accountId: String): PlayerSkin? {
        val index = loaded().first()
        val skin = index.offline[accountId]?.let { id -> index.skins.firstOrNull { it.id == id } } ?: return null
        return PlayerSkin(file(skin.id).absolutePath, skin.variant == SkinVariant.SLIM)
    }

    /** A null [id] goes back to no skin. */
    suspend fun setOffline(accountId: String, id: String?) = edit { current ->
        current.copy(offline = if (id == null) current.offline - accountId else current.offline + (accountId to id))
    }

    private fun loaded(): Flow<Index> = flow {
        if (index.value == null) mutex.withLock { if (index.value == null) index.value = read() }
        emitAll(index.filterNotNull())
    }

    private suspend fun edit(change: suspend (Index) -> Index) = mutex.withLock {
        val current = index.value?.takeIf { !readFailed } ?: read()
        if (readFailed) {
            withContext(io) {
                if (!indexFile.renameTo(File(dir, "library.json.bad"))) throw IOException("Could not read the skin library")
            }
            readFailed = false
        }
        val next = change(current)
        withContext(io) {
            dir.mkdirs()
            val tmp = File(dir, "library.json.tmp")
            tmp.writeText(json.encodeToString(Index.serializer(), next))
            if (!tmp.renameTo(indexFile)) throw IOException("Could not save the skin library")
        }
        index.value = next
    }

    private suspend fun read(): Index = withContext(io) {
        val stored = if (!indexFile.exists()) {
            Index()
        } else {
            runCatching { json.decodeFromString(Index.serializer(), indexFile.readText()) }.getOrNull()
        }
        readFailed = stored == null
        (stored ?: Index()).let { i -> i.copy(skins = i.skins.filter { file(it.id).isFile }) }
    }

    private fun clean(name: String?) = name?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() }

    /** [name], or with " (2)", " (3)" and so on when another skin has it. */
    private fun unique(name: String?, id: String, skins: List<LibrarySkin>): String? {
        if (name == null) return null
        val taken = skins.filter { it.id != id }.mapNotNullTo(HashSet()) { it.name }
        if (name !in taken) return name
        return generateSequence(2) { it + 1 }.map { n -> " ($n)".let { name.take(MAX_NAME - it.length).trimEnd() + it } }.first { it !in taken }
    }

    companion object {
        const val MAX_NAME = 32
        private const val MAX_SKINS = 48
        private val json = Json { ignoreUnknownKeys = true }
    }
}
