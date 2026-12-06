package com.phonelauncher.content.testing

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.install.FabricLikeInstaller
import com.phonelauncher.content.install.ForgeLikeInstaller
import com.phonelauncher.content.install.VanillaInstaller
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.InstanceRepository
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.io.File

class Harness(root: File, wrapClient: (OkHttpClient) -> OkHttpClient = { it }) : AutoCloseable {
    val apis = FakeApis()
    val paths = FakePaths(root)
    val io = Dispatchers.IO
    val client = wrapClient(apis.client)
    val http = ContentHttp(client, io)
    val downloader = FakeDownloader(client)
    val versions = MojangVersionRepository(http, paths, io)
    val store = LaunchProfileStore(paths, io)

    fun installer(instances: InstanceRepository, engine: Engine = FakeEngine { _, _ -> Result.success(Unit) }) =
        DefaultInstanceInstaller(
            vanilla = VanillaInstaller(versions, http, downloader, paths, io),
            fabricLike = FabricLikeInstaller(http, versions, paths, io),
            forgeLike = ForgeLikeInstaller(http, versions, downloader, engine, paths, io),
            store = store,
            instances = instances,
            downloader = downloader,
            paths = paths,
            io = io,
        )

    fun routeMojang() = apis
        .routeFixture("piston-meta.mojang.com/mc/game/version_manifest_v2.json", "mojang/version_manifest_v2.json")
        .routeFixture("piston-meta.mojang.com/v1/packages/$VERSION_JSON_HASH/1.21.1.json", "mojang/1.21.1.json")
        .routeFixture("piston-meta.mojang.com/v1/packages/$ASSET_INDEX_HASH/17.json", "mojang/17.json")

    override fun close() = apis.close()

    companion object {
        /** Path segments of the recorded URLs; the fixtures' own hashes differ because they were trimmed. */
        const val VERSION_JSON_HASH = "680a0454142eaf3a3bac6fc3e96879a726fd0518"
        const val ASSET_INDEX_HASH = "b4c5b00becac17e3f7e88d8f55c8c01107cc9de9"
    }
}
