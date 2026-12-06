package com.phonelauncher.content.mods

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.versions.Endpoints
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import javax.inject.Inject
import javax.inject.Singleton

/** Raw Modrinth v2 client; also meant for the .mrpack importer (version files by hash, versions by id). */
@Singleton
class ModrinthApi @Inject constructor(private val http: ContentHttp) {

    @Serializable
    data class SearchResponse(
        val hits: List<SearchHit> = emptyList(),
        val offset: Int = 0,
        val limit: Int = 0,
        @SerialName("total_hits") val totalHits: Int = 0,
    )

    @Serializable
    data class SearchHit(
        @SerialName("project_id") val projectId: String,
        @SerialName("project_type") val projectType: String? = null,
        val slug: String? = null,
        val author: String? = null,
        val title: String,
        val description: String = "",
        val categories: List<String> = emptyList(),
        @SerialName("display_categories") val displayCategories: List<String> = emptyList(),
        val versions: List<String> = emptyList(),
        val downloads: Long = 0,
        @SerialName("icon_url") val iconUrl: String? = null,
        @SerialName("latest_version") val latestVersion: String? = null,
    )

    @Serializable
    data class Project(
        val id: String,
        val slug: String? = null,
        @SerialName("project_type") val projectType: String? = null,
        val title: String,
        val description: String = "",
        val categories: List<String> = emptyList(),
        val loaders: List<String> = emptyList(),
        @SerialName("game_versions") val gameVersions: List<String> = emptyList(),
        val downloads: Long = 0,
        @SerialName("icon_url") val iconUrl: String? = null,
    )

    @Serializable
    data class Version(
        val id: String,
        @SerialName("project_id") val projectId: String,
        val name: String? = null,
        @SerialName("version_number") val versionNumber: String? = null,
        @SerialName("game_versions") val gameVersions: List<String> = emptyList(),
        val loaders: List<String> = emptyList(),
        @SerialName("version_type") val versionType: String? = null,
        @SerialName("date_published") val datePublished: String? = null,
        val files: List<VersionFile> = emptyList(),
        val dependencies: List<Dependency> = emptyList(),
        val changelog: String? = null,
    )

    @Serializable
    data class VersionFile(
        val url: String,
        val filename: String,
        val primary: Boolean = false,
        val size: Long? = null,
        val hashes: Map<String, String> = emptyMap(),
    )

    @Serializable
    data class Dependency(
        @SerialName("version_id") val versionId: String? = null,
        @SerialName("project_id") val projectId: String? = null,
        @SerialName("file_name") val fileName: String? = null,
        @SerialName("dependency_type") val dependencyType: String,
    )

    @Serializable
    data class CategoryTag(
        val name: String,
        @SerialName("project_type") val projectType: String,
        val header: String = "",
    )

    @Serializable
    private data class UpdateRequest(
        val hashes: List<String>,
        val algorithm: String,
        val loaders: List<String>,
        @SerialName("game_versions") val gameVersions: List<String>,
    )

    @Serializable
    private data class HashesRequest(val hashes: List<String>, val algorithm: String)

    suspend fun search(query: String, facets: List<List<String>>, offset: Int, limit: Int, index: String = "relevance"): SearchResponse {
        val url = "${Endpoints.MODRINTH_API}/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("facets", jsonArrayOfArrays(facets))
            .addQueryParameter("index", index)
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("limit", limit.toString())
            .build()
        return http.getJson(url.toString(), SearchResponse.serializer())
    }

    suspend fun categories(): List<CategoryTag> =
        http.getJson("${Endpoints.MODRINTH_API}/tag/category", ListSerializer(CategoryTag.serializer()))

    suspend fun project(idOrSlug: String): Project {
        val url = "${Endpoints.MODRINTH_API}/project".toHttpUrl().newBuilder().addPathSegment(idOrSlug).build()
        return http.getJson(url.toString(), Project.serializer())
    }

    /** Several projects, [PROJECTS_PER_CALL] per call to keep URLs short; ids Modrinth doesn't know are left out. */
    suspend fun projects(ids: List<String>): List<Project> = ids.distinct().chunked(PROJECTS_PER_CALL).flatMap { chunk ->
        val url = "${Endpoints.MODRINTH_API}/projects".toHttpUrl().newBuilder()
            .addQueryParameter("ids", jsonArray(chunk))
            .build()
        http.getJson(url.toString(), ListSerializer(Project.serializer()))
    }

    suspend fun projectVersions(idOrSlug: String, gameVersions: List<String>?, loaders: List<String>?): List<Version> {
        val url = "${Endpoints.MODRINTH_API}/project".toHttpUrl().newBuilder()
            .addPathSegment(idOrSlug).addPathSegment("version")
            .apply {
                gameVersions?.let { addQueryParameter("game_versions", jsonArray(it)) }
                loaders?.let { addQueryParameter("loaders", jsonArray(it)) }
            }
            .build()
        return http.getJson(url.toString(), ListSerializer(Version.serializer()))
    }

    suspend fun version(id: String): Version {
        val url = "${Endpoints.MODRINTH_API}/version".toHttpUrl().newBuilder().addPathSegment(id).build()
        return http.getJson(url.toString(), Version.serializer())
    }

    /** Several versions, [PROJECTS_PER_CALL] per call; ids Modrinth doesn't know are left out. */
    suspend fun versions(ids: List<String>): List<Version> = ids.distinct().chunked(PROJECTS_PER_CALL).flatMap { chunk ->
        val url = "${Endpoints.MODRINTH_API}/versions".toHttpUrl().newBuilder()
            .addQueryParameter("ids", jsonArray(chunk))
            .build()
        http.getJson(url.toString(), ListSerializer(Version.serializer()))
    }

    /** Latest version for each file hash that fits the given loaders and game versions. */
    suspend fun latestForHashes(hashes: List<String>, algorithm: String, loaders: List<String>, gameVersions: List<String>): Map<String, Version> {
        if (hashes.isEmpty()) return emptyMap()
        val body = ContentJson.encodeToString(UpdateRequest.serializer(), UpdateRequest(hashes, algorithm, loaders, gameVersions))
        return http.postJsonDecoded("${Endpoints.MODRINTH_API}/version_files/update", body, MapSerializer(String.serializer(), Version.serializer()))
    }

    /** The version each file hash belongs to; the .mrpack importer can use this to identify files. */
    suspend fun versionsForHashes(hashes: List<String>, algorithm: String, maxWaitS: Long = ContentHttp.MAX_WAIT_S): Map<String, Version> {
        if (hashes.isEmpty()) return emptyMap()
        val body = ContentJson.encodeToString(HashesRequest.serializer(), HashesRequest(hashes, algorithm))
        return http.postJsonDecoded("${Endpoints.MODRINTH_API}/version_files", body, MapSerializer(String.serializer(), Version.serializer()), maxWaitS = maxWaitS)
    }

    companion object {
        const val PROJECTS_PER_CALL = 200
    }

    private fun jsonArray(values: List<String>) = JsonArray(values.map(::JsonPrimitive)).toString()

    private fun jsonArrayOfArrays(values: List<List<String>>) =
        JsonArray(values.map { group -> JsonArray(group.map(::JsonPrimitive)) }).toString()
}
