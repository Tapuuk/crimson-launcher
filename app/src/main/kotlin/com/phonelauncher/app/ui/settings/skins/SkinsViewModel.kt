package com.phonelauncher.app.ui.settings.skins

import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.ui.components.LookupsLimited
import com.phonelauncher.app.ui.components.NoPlayerSkin
import com.phonelauncher.app.ui.components.NoSuchPlayer
import com.phonelauncher.app.ui.components.NotATexture
import com.phonelauncher.app.ui.components.SkinPreview
import com.phonelauncher.app.ui.components.SkinTextures
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.MAX_SKIN_BYTES
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A skin in the phone's library, with its front view once rendered. */
data class LibraryItem(val skin: LibrarySkin, val front: ImageBitmap?)

/** A skin picked or fetched but not used yet, waiting for the player to choose its model. */
class SkinDraft(val png: ByteArray, val preview: SkinPreview, val variant: SkinVariant, val name: String? = null)

/** A skin read from a file or the network, with the name and model it came with, if any. */
private class Fetched(val png: ByteArray, val name: String? = null, val variant: SkinVariant? = null)

private class LocalFileException(cause: Throwable? = null) : IOException(cause)

data class SkinsUiState(
    val account: Account? = null,
    /** Minecraft's view of a Microsoft account's skin and capes; offline players have none. */
    val profile: SkinProfile? = null,
    val current: SkinPreview? = null,
    /** The library entry the current skin is, when it is in the library. */
    val currentId: String? = null,
    /** The model the next upload uses until a skin exists to change. */
    val variant: SkinVariant = SkinVariant.CLASSIC,
    val library: List<LibraryItem> = emptyList(),
    val draft: SkinDraft? = null,
    val busy: Boolean = false,
    val loadError: AuthError? = null,
    val accountMissing: Boolean = false,
    /** The profile has a skin URL, but its texture could not be fetched or decoded. */
    val previewFailed: Boolean = false,
) {
    val offline: Boolean get() = account?.isOffline == true
    val loading: Boolean get() = !accountMissing && (account == null || (!offline && profile == null && loadError == null))
    /** Minecraft's profile couldn't be loaded, or the account is gone; the page shows an explicit error. */
    val failed: Boolean get() = accountMissing || (!offline && profile == null && loadError != null)
    val hasSkin: Boolean get() = if (offline) currentId != null else profile?.skinUrl != null
}

sealed interface SkinsEvent {
    data object Uploaded : SkinsEvent
    data object Reset : SkinsEvent
    data object NotASkin : SkinsEvent
    data object BadLink : SkinsEvent
    data object BadName : SkinsEvent
    data object NoSuchPlayer : SkinsEvent
    data object PlayerHasNoSkin : SkinsEvent
    /** The phone couldn't read or write a skin file. */
    data object NotSaved : SkinsEvent
    data class Failed(val error: AuthError) : SkinsEvent
}

@HiltViewModel(assistedFactory = SkinsViewModel.Factory::class)
class SkinsViewModel @AssistedInject constructor(
    @Assisted private val accountId: String,
    private val accounts: AccountManager,
    private val textures: SkinTextures,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(accountId: String): SkinsViewModel
    }

    private val library = textures.library
    private val resolvedAccount = MutableStateFlow<Account?>(null)
    private val local = MutableStateFlow(SkinsUiState())
    private val fronts = MutableStateFlow<Map<Pair<String, SkinVariant>, ImageBitmap>>(emptyMap())
    private val _events = Channel<SkinsEvent>(Channel.BUFFERED)
    val events: Flow<SkinsEvent> = _events.receiveAsFlow()

    val state: StateFlow<SkinsUiState> = combine(local, accounts.accounts, library.skins, fronts) { s, list, skins, f ->
        s.copy(account = list.firstOrNull { it.id == accountId }, library = skins.map { LibraryItem(it, f[it.id to it.variant]) })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SkinsUiState())

    init {
        viewModelScope.launch {
            accounts.accounts
                .map { it.firstOrNull { a -> a.id == accountId } }
                .distinctUntilChangedBy { it?.let { a -> a.id to a.isOffline } }
                .collectLatest { account ->
                    resolvedAccount.value = account
                    if (account == null) {
                        local.update {
                            it.copy(
                                accountMissing = true,
                                profile = null,
                                current = null,
                                currentId = null,
                                previewFailed = false,
                                loadError = null,
                            )
                        }
                    } else {
                        local.update { it.copy(accountMissing = false) }
                        if (account.isOffline) {
                            library.offlineSkins.collect { showLocal(it[accountId]) }
                        } else {
                            change { accounts.skins(accountId) }
                        }
                    }
                }
        }
        viewModelScope.launch {
            library.skins.collect { skins ->
                for (s in skins) {
                    val key = s.id to s.variant
                    if (key in fronts.value) continue
                    val front = runCatching { textures.preview(library.bytes(s.id), s.variant == SkinVariant.SLIM)?.front }.getOrNull() ?: continue
                    fronts.update { it + (key to front) }
                }
            }
        }
    }

    private fun currentAccount(): Account? = resolvedAccount.value ?: state.value.account

    fun pickFile(uri: Uri) = draftFrom {
        withContext(io) {
            try {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw LocalFileException()
                stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_SKIN_BYTES) return@withContext null
                    }
                    Fetched(out.toByteArray())
                }
            } catch (e: SecurityException) {
                throw LocalFileException(e)
            } catch (e: IOException) {
                if (e is LocalFileException) throw e
                throw LocalFileException(e)
            }
        }
    }

    /** Offline players stay off the network, so they can't fetch a link. */
    fun importLink(text: String) {
        val account = currentAccount() ?: return
        if (account.isOffline) return
        val link = SkinTextures.textureLink(text)
        if (link == null) {
            _events.trySend(SkinsEvent.BadLink)
            return
        }
        draftFrom { Fetched(textures.bytes(link)) }
    }

    /** The skin another player wears now, under their name; offline players stay off the network. */
    fun importUser(text: String) {
        val account = currentAccount() ?: return
        if (account.isOffline) return
        if (!SkinTextures.isPlayerName(text)) {
            _events.trySend(SkinsEvent.BadName)
            return
        }
        draftFrom {
            val player = textures.playerSkin(text)
            Fetched(textures.bytes(player.url), player.name, player.variant)
        }
    }

    fun setDraftVariant(variant: SkinVariant) {
        val draft = local.value.draft ?: return
        if (draft.variant == variant) return
        val updated = SkinDraft(draft.png, draft.preview, variant, draft.name)
        local.update { if (it.draft === draft) it.copy(draft = updated) else it }
        viewModelScope.launch {
            val preview = textures.preview(updated.png, variant == SkinVariant.SLIM) ?: return@launch
            local.update { if (it.draft === updated) it.copy(draft = SkinDraft(updated.png, preview, variant, updated.name)) else it }
        }
    }

    fun dismissDraft() = local.update { it.copy(draft = null) }

    fun confirmDraft() {
        val draft = local.value.draft ?: return
        local.update { it.copy(draft = null) }
        wear(draft.png, draft.variant, draft.name)
    }

    fun use(item: LibraryItem) = onPhone {
        wear(library.bytes(item.skin.id), item.skin.variant)
    }

    fun remove(item: LibraryItem) {
        val account = currentAccount() ?: return
        if (!account.isOffline && item.skin.id == local.value.currentId) return
        onPhone { library.remove(item.skin.id) }
    }

    fun rename(item: LibraryItem, name: String) = onPhone { library.rename(item.skin.id, name) }

    fun retry() {
        val account = currentAccount() ?: return
        if (account.isOffline) return
        local.update { it.copy(loadError = null, previewFailed = false) }
        change { accounts.skins(accountId) }
    }

    fun reset() {
        val account = currentAccount() ?: return
        if (account.isOffline) {
            onPhone {
                library.setOffline(accountId, null)
                _events.send(SkinsEvent.Reset)
            }
        } else {
            change(SkinsEvent.Reset) { accounts.resetSkin(accountId) }
        }
    }

    /** Mojang has no call to change only the model, so the current skin goes up again with the new one. */
    fun setVariant(variant: SkinVariant) {
        val account = currentAccount() ?: return
        if (local.value.busy) return
        if (account.isOffline) {
            val id = local.value.currentId ?: return
            onPhone {
                library.add(library.bytes(id), variant)
                showLocal(id)
            }
            return
        }
        val url = local.value.profile?.skinUrl
        local.update { it.copy(variant = variant) }
        if (url == null || local.value.profile?.variant == variant) return
        change { accounts.uploadSkin(accountId, textures.bytes(url), variant) }
    }

    fun setCape(capeId: String?) {
        val account = currentAccount() ?: return
        if (account.isOffline || capeId == local.value.profile?.activeCapeId) return
        change { accounts.setCape(accountId, capeId) }
    }

    /** Makes [png] the account's skin: uploaded for a Microsoft account, kept on the phone for an offline player. */
    private fun wear(png: ByteArray, variant: SkinVariant, name: String? = null) {
        val account = currentAccount() ?: return
        if (account.isOffline) {
            onPhone {
                val skin = library.add(png, variant, name)
                library.setOffline(accountId, skin.id)
                _events.send(SkinsEvent.Uploaded)
            }
        } else {
            change(SkinsEvent.Uploaded, name) { accounts.uploadSkin(accountId, png, variant) }
        }
    }

    private fun draftFrom(load: suspend () -> Fetched?) {
        if (local.value.busy) return
        local.update { it.copy(busy = true) }
        viewModelScope.launch {
            val event = try {
                val fetched = load()
                val variant = fetched?.variant
                val preview = fetched?.let { textures.preview(it.png, variant?.let { v -> v == SkinVariant.SLIM }) }
                if (fetched == null || preview == null) {
                    SkinsEvent.NotASkin
                } else {
                    val model = variant ?: if (preview.looksSlim) SkinVariant.SLIM else SkinVariant.CLASSIC
                    local.update { it.copy(draft = SkinDraft(fetched.png, preview, model, fetched.name)) }
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotATexture) {
                SkinsEvent.NotASkin
            } catch (e: NoSuchPlayer) {
                SkinsEvent.NoSuchPlayer
            } catch (e: NoPlayerSkin) {
                SkinsEvent.PlayerHasNoSkin
            } catch (e: LocalFileException) {
                SkinsEvent.NotSaved
            } catch (e: LookupsLimited) {
                SkinsEvent.Failed(AuthError.TooManyRequests())
            } catch (e: IOException) {
                SkinsEvent.Failed(AuthError.Network(e))
            }
            local.update { it.copy(busy = false) }
            event?.let { _events.send(it) }
        }
    }

    private suspend fun showLocal(id: String?) {
        val skin = id?.let { i -> library.skins.first().firstOrNull { it.id == i } }
        val preview = skin?.let { runCatching { textures.preview(library.bytes(it.id), it.variant == SkinVariant.SLIM) }.getOrNull() }
        local.update {
            it.copy(
                currentId = skin?.id,
                current = preview,
                variant = skin?.variant ?: SkinVariant.CLASSIC,
                previewFailed = skin != null && preview == null,
            )
        }
    }

    /** Shows the Microsoft account's current skin and keeps it in the library, so the player can come back to it. */
    private suspend fun showRemote(profile: SkinProfile, name: String? = null) {
        val url = profile.skinUrl
        if (url == null) {
            local.update { it.copy(current = null, currentId = null, previewFailed = false) }
            return
        }
        try {
            val png = textures.bytes(url)
            val cape = profile.capes.firstOrNull { it.id == profile.activeCapeId }?.url?.takeIf { it.isNotEmpty() }
            val preview = textures.preview(png, profile.variant == SkinVariant.SLIM, cape)
            val kept = runCatching { library.add(png, profile.variant, name) }.getOrNull()
            local.update { it.copy(current = preview, currentId = kept?.id, previewFailed = preview == null) }
        } catch (e: IOException) {
            local.update { it.copy(current = null, currentId = null, previewFailed = true) }
        }
    }

    private fun change(done: SkinsEvent? = null, name: String? = null, call: suspend () -> SkinProfile) {
        if (local.value.busy) return
        local.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val initial = local.value.profile == null
                val before = local.value.profile?.skinUrl
                val profile = call()
                // On first load, decode the skin before revealing the page so the preview card does not jump.
                if (!initial) local.update { it.copy(profile = profile, variant = profile.variant, loadError = null) }
                // The name belongs to the uploaded skin, so it only goes on a skin Minecraft actually changed to.
                showRemote(profile, name.takeIf { profile.skinUrl != before })
                local.update {
                    if (initial) it.copy(profile = profile, variant = profile.variant, loadError = null, busy = false)
                    else it.copy(busy = false)
                }
                done?.let { _events.send(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                local.update { it.copy(busy = false, variant = it.profile?.variant ?: it.variant) }
                if (local.value.profile == null) local.update { it.copy(loadError = e) }
                _events.send(SkinsEvent.Failed(e))
            } catch (e: IOException) {
                val error = AuthError.Network(e)
                local.update { it.copy(busy = false, variant = it.profile?.variant ?: it.variant) }
                if (local.value.profile == null) local.update { it.copy(loadError = error) }
                _events.send(SkinsEvent.Failed(error))
            }
        }
    }

    /** Work on the phone's own skin files, where a full disk or a missing file shows a message instead of crashing. */
    private fun onPhone(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _events.send(SkinsEvent.NotSaved)
            } catch (e: IllegalArgumentException) {
                _events.send(SkinsEvent.NotASkin)
            }
        }
    }
}
