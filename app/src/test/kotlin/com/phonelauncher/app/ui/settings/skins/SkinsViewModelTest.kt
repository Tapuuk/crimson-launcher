package com.phonelauncher.app.ui.settings.skins

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.ui.settings.skins.FakeTextureHost.Companion.reply
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.SignInRequest
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.FileNotFoundException
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinsViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val host = FakeTextureHost()
    private val textures by lazy { host.textures(FakeLauncherPaths(tmp.root)) }

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(accounts: Recorder): Pair<SkinsViewModel, List<SkinsEvent>> {
        val vm = SkinsViewModel(accounts.account.id, accounts, textures, ApplicationProvider.getApplicationContext<Context>(), Dispatchers.Unconfined)
        val events = mutableListOf<SkinsEvent>()
        backgroundScope.launch(main) { vm.state.collect {} }
        backgroundScope.launch(main) { vm.events.collect { events += it } }
        return vm to events
    }

    @Test
    fun anOfflinePlayerNeverReachesTheNetworkOrMinecraft() = runTest(main) {
        val accounts = Recorder(OFFLINE)
        val (vm, events) = open(accounts)
        val skin = textures.library.add(skinPng(), SkinVariant.CLASSIC)

        vm.importLink(HASH)
        vm.use(LibraryItem(skin, null))
        assertEquals(skin.id, vm.state.value.currentId)
        vm.setVariant(SkinVariant.SLIM)
        vm.setCape(null)
        vm.reset()

        assertEquals(listOf(SkinsEvent.Uploaded, SkinsEvent.Reset), events)
        assertTrue(textures.library.offlineSkins.first().isEmpty())
        assertEquals(SkinVariant.SLIM, textures.library.skins.first().single().variant)
        assertTrue(accounts.calls.isEmpty())
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun aNetworkFailureOnFirstLoadShowsAnErrorInsteadOfSpinning() = runTest(main) {
        val accounts = Recorder(MICROSOFT).apply { load = { throw IOException("offline") } }
        val (vm, _) = open(accounts)
        assertTrue(vm.state.value.loadError is AuthError.Network)
        assertTrue(vm.state.value.failed)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun aRateLimitedLoadShowsItsErrorAndRetryLoadsTheProfile() = runTest(main) {
        val accounts = Recorder(MICROSOFT).apply { load = { throw AuthError.TooManyRequests() } }
        val (vm, _) = open(accounts)
        assertTrue(vm.state.value.loadError is AuthError.TooManyRequests)
        assertTrue(vm.state.value.failed)

        accounts.load = { NO_SKIN }
        vm.retry()
        assertNull(vm.state.value.loadError)
        assertFalse(vm.state.value.failed)
        assertEquals(NO_SKIN, vm.state.value.profile)
        assertEquals(listOf("skins", "skins"), accounts.calls)
    }

    @Test
    fun aRefusedUploadIsReportedAndFreesThePage() = runTest(main) {
        val refused = AuthError.Other("Minecraft didn't accept this skin.")
        val accounts = Recorder(MICROSOFT).apply { upload = { throw refused } }
        val (vm, events) = open(accounts)
        val skin = textures.library.add(skinPng(), SkinVariant.CLASSIC)
        vm.use(LibraryItem(skin, null))
        assertEquals(listOf<SkinsEvent>(SkinsEvent.Failed(refused)), events)
        assertFalse(vm.state.value.busy)
        assertEquals(NO_SKIN, vm.state.value.profile)
    }

    @Test
    fun aSkinFileThatIsGoneShowsAMessageInsteadOfCrashing() = runTest(main) {
        val (vm, events) = open(Recorder(OFFLINE))
        val skin = textures.library.add(skinPng(), SkinVariant.CLASSIC)
        textures.library.file(skin.id).delete()
        vm.use(LibraryItem(skin, null))
        assertEquals(listOf(SkinsEvent.NotSaved), events)
    }

    @Test
    fun aLinkWithNoSkinBehindItIsNotASkinAndAFailedFetchIsTheNetwork() = runTest(main) {
        val (vm, events) = open(Recorder(MICROSOFT))
        host.answer = { reply(it, 404) }
        vm.importLink(HASH)
        host.answer = { reply(it, 200, ByteArray(300 * 1024)) }
        vm.importLink(HASH)
        host.answer = { throw IOException("offline") }
        vm.importLink(HASH)
        assertEquals(SkinsEvent.NotASkin, events[0])
        assertEquals(SkinsEvent.NotASkin, events[1])
        assertTrue((events[2] as SkinsEvent.Failed).error is AuthError.Network)
        assertNull(vm.state.value.draft)
    }

    @Test
    fun aSkinImportedFromAPlayerKeepsTheirNameAndModelInTheLibrary() = runTest(main) {
        val png = skinPng()
        host.answer = { r ->
            when (r.url.host) {
                "api.minecraftservices.com" -> reply(r, 200, """{"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch"}""".toByteArray())
                "sessionserver.mojang.com" -> {
                    val t = """{"textures":{"SKIN":{"url":"$TEXTURE$HASH","metadata":{"model":"slim"}}}}"""
                    reply(r, 200, """{"properties":[{"name":"textures","value":"${java.util.Base64.getEncoder().encodeToString(t.toByteArray())}"}]}""".toByteArray())
                }
                else -> reply(r, 200, png)
            }
        }
        val accounts = Recorder(MICROSOFT).apply { upload = { NO_SKIN.copy(skinUrl = TEXTURE + HASH, variant = SkinVariant.SLIM) } }
        val (vm, events) = open(accounts)
        vm.importUser("bad name!")
        vm.importUser("notch")
        val draft = vm.state.value.draft!!
        assertEquals("Notch", draft.name)
        assertEquals(SkinVariant.SLIM, draft.variant)
        vm.confirmDraft()

        assertEquals(listOf(SkinsEvent.BadName, SkinsEvent.Uploaded), events)
        assertEquals("upload", accounts.calls.last())
        assertEquals(SkinVariant.SLIM, accounts.uploaded)
        val kept = textures.library.skins.first().single()
        assertEquals("Notch", kept.name)
        assertEquals(kept.id, vm.state.value.currentId)
    }

    @Test
    fun aRefusedChangeDoesNotPutThePlayersNameOnTheSkinStillWorn() = runTest(main) {
        host.answer = { r ->
            when (r.url.host) {
                "api.minecraftservices.com" -> reply(r, 200, """{"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch"}""".toByteArray())
                "sessionserver.mojang.com" -> {
                    val t = """{"textures":{"SKIN":{"url":"${TEXTURE}abcdef0123456789"}}}"""
                    reply(r, 200, """{"properties":[{"name":"textures","value":"${java.util.Base64.getEncoder().encodeToString(t.toByteArray())}"}]}""".toByteArray())
                }
                else -> reply(r, 200, skinPng(fill = { x, _ -> if (r.url.encodedPath.endsWith(HASH)) 0xFF336699.toInt() else 0xFF000000.toInt() or x }))
            }
        }
        val worn = NO_SKIN.copy(skinUrl = TEXTURE + HASH)
        val accounts = Recorder(MICROSOFT).apply { load = { worn }; upload = { worn } }
        val (vm, _) = open(accounts)
        vm.importUser("Notch")
        vm.confirmDraft()
        assertEquals(listOf<String?>(null), textures.library.skins.first().map { it.name })
    }

    @Test
    fun theSkinAMicrosoftAccountWearsStaysInTheLibrary() = runTest(main) {
        host.answer = { reply(it, 200, skinPng()) }
        val (vm, _) = open(Recorder(MICROSOFT).apply { load = { NO_SKIN.copy(skinUrl = TEXTURE + HASH) } })
        val worn = textures.library.skins.first().single()
        assertEquals(worn.id, vm.state.value.currentId)
        vm.remove(LibraryItem(worn, null))
        assertEquals(listOf(worn.id), textures.library.skins.first().map { it.id })

        val other = textures.library.add(skinPng { x, _ -> 0xFF000000.toInt() or x }, SkinVariant.CLASSIC)
        vm.remove(LibraryItem(other, null))
        assertEquals(listOf(worn.id), textures.library.skins.first().map { it.id })
    }

    @Test
    fun anOfflinePlayerCannotImportFromAUser() = runTest(main) {
        val (vm, events) = open(Recorder(OFFLINE))
        vm.importUser("Notch")
        assertTrue(events.isEmpty())
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun pickFilePermissionOrMissingFileEmitsNotSavedInsteadOfNetworkError() = runTest(main) {
        val provider = Robolectric.buildContentProvider(FailingSkinProvider::class.java)
            .create(ProviderInfo().apply { authority = FailingSkinProvider.AUTHORITY; exported = true })
            .get()
        val (vm, events) = open(Recorder(MICROSOFT))

        provider.failure = SecurityException("permission denied")
        vm.pickFile(Uri.parse("content://${FailingSkinProvider.AUTHORITY}/denied.png"))
        vm.pickFile(Uri.parse("content://${FailingSkinProvider.AUTHORITY}/missing.png"))

        assertEquals(listOf(SkinsEvent.NotSaved, SkinsEvent.NotSaved), events)
        assertFalse(vm.state.value.busy)
    }

    class FailingSkinProvider : ContentProvider() {
        var failure: RuntimeException? = null

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            if (uri.lastPathSegment == "missing.png") throw FileNotFoundException("missing")
            failure?.let { throw it }
            return null
        }

        companion object {
            const val AUTHORITY = "test.failing.skins"
        }
    }

    private class Recorder(val account: Account) : AccountManager {
        val calls = mutableListOf<String>()
        var load: () -> SkinProfile = { NO_SKIN }
        var upload: () -> SkinProfile = { NO_SKIN }
        var uploaded: SkinVariant? = null
        override val accounts: Flow<List<Account>> = flowOf(listOf(account))
        override val active: StateFlow<Account?> = MutableStateFlow(account)
        override val offlineUnlocked: Flow<Boolean> = flowOf(true)
        override suspend fun beginSignIn(): SignInRequest = error("unused")
        override suspend fun completeSignIn(redirect: String): Account = error("unused")
        override fun deviceCodeSignIn(): Flow<DeviceCodeState> = error("unused")
        override suspend fun fresh(accountId: String): Account = account.also { calls += "fresh" }
        override suspend fun createOffline(name: String): Account = error("unused")
        override suspend fun setActive(accountId: String) = Unit
        override suspend fun signOut(accountId: String) = Unit
        override suspend fun move(accountId: String, by: Int) = Unit
        override suspend fun refresh(accountId: String): Account = account.also { calls += "refresh" }
        override suspend fun skins(accountId: String): SkinProfile = run { calls += "skins"; load() }
        override suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile {
            calls += "upload"
            uploaded = variant
            return upload()
        }
        override suspend fun resetSkin(accountId: String): SkinProfile = NO_SKIN.also { calls += "reset" }
        override suspend fun setCape(accountId: String, capeId: String?): SkinProfile = NO_SKIN.also { calls += "cape" }
    }

    private companion object {
        val NO_SKIN = SkinProfile(skinUrl = null, variant = SkinVariant.CLASSIC, capes = emptyList(), activeCapeId = null)
        val MICROSOFT = Account("ms-1", "Steve_Builds", "uuid1", "xuid", ownsGame = true, accessTokenExpiresAtEpochMs = 0)
        val OFFLINE = Account("offline:alex", "Alex_Offline", "uuid2", null, ownsGame = false, accessTokenExpiresAtEpochMs = 0, type = AccountType.OFFLINE)
    }
}
