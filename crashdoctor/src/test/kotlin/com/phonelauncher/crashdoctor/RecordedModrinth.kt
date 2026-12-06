package com.phonelauncher.crashdoctor

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.crashdoctor.testing.FileModInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun resource(path: String): ByteArray? = RecordedModrinth::class.java.classLoader!!.getResourceAsStream(path)?.use { it.readBytes() }

/**
 * Serves Modrinth responses recorded for a Fabric 1.21.1 instance (resources/modrinth): search by query text,
 * project and project versions by project id. Anything not recorded is a 404, so an unexpected call fails the test.
 */
class RecordedModrinth : AutoCloseable {
    val searches = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<String>()
    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.url
                requests += url.encodedPath + "?" + url.query
                val parts = url.pathSegments.drop(2).map { SLUGS[it] ?: it }
                val file = when {
                    parts == listOf("search") -> {
                        val q = url.queryParameter("query")!!
                        searches += q
                        "modrinth/search/${q.replace(' ', '+')}.json"
                    }
                    parts.size == 2 && parts[0] == "project" -> "modrinth/project/${parts[1]}.json"
                    parts.size == 3 && parts[0] == "project" && parts[2] == "version" -> "modrinth/versions/${parts[1]}.json"
                    else -> null
                }
                val body = file?.let(::resource) ?: return MockResponse.Builder().code(404).build()
                return MockResponse.Builder().code(200).body(Buffer().write(body)).build()
            }
        }
        server.start()
    }

    private val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val original = chain.request().url
        val rewritten = server.url("/${original.host}${original.encodedPath}").newBuilder().encodedQuery(original.encodedQuery).build()
        chain.proceed(chain.request().newBuilder().url(rewritten).build())
    }).build()

    val repository = ModrinthRepository(ModrinthApi(ContentHttp(client, Dispatchers.IO)))

    override fun close() = server.close()

    private companion object {
        val SLUGS = mapOf("fabric-api" to "P7dR8mSH", "sodium" to "AANobbMI", "iris" to "YL57xq9U", "cloth-config" to "9s6osm5g")
    }
}

/**
 * "Downloads" a jar rebuilt from the descriptors recorded out of the real file (resources/modrinth/jar/<projectId>.json):
 * top-level fabric.mod.json and every nested jar's descriptor, so mod ids and provides are the real ones.
 */
class RecordedJarInstaller(private val paths: LauncherPaths) : ModInstaller by FileModInstaller(paths) {
    val fetched = CopyOnWriteArrayList<String>()

    override suspend fun fetch(meta: ModMetadata): File {
        val projectId = meta.projectId!!
        fetched += projectId
        val recorded = resource("modrinth/jar/$projectId.json") ?: throw IOException("no recorded jar for $projectId")
        val root = Json.parseToJsonElement(String(recorded)).jsonObject
        val target = File(paths.cacheDir, "scan/${meta.fileName}").apply { parentFile!!.mkdirs() }
        ZipOutputStream(target.outputStream()).use { z ->
            root.getValue("descriptors").jsonObject.forEach { (name, text) -> z.entry(name, text.jsonPrimitive.content.toByteArray()) }
            root.getValue("nested").jsonObject.forEach { (name, files) ->
                val nested = java.io.ByteArrayOutputStream()
                ZipOutputStream(nested).use { n -> files.jsonObject.forEach { (f, text) -> n.entry(f, text.jsonPrimitive.content.toByteArray()) } }
                z.entry(name, nested.toByteArray())
            }
        }
        return target
    }

    override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
        val dir = paths.modsDir(instance.id).apply { mkdirs() }
        val target = File(dir, meta.fileName!!)
        if (!cached.renameTo(target)) throw IOException("move failed")
        File(dir, "${meta.fileName}.disabled").delete()
        return InstalledMod(target.name, true, FileModInstaller.sha1(target), target.length(), meta)
    }

    private fun ZipOutputStream.entry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }
}
