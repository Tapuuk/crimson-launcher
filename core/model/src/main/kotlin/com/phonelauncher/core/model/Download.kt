package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class DownloadRequest(
    val url: String,
    val destPath: String,
    val sha1: String? = null,
    val sha512: String? = null,
    val sizeBytes: Long? = null,
    val md5: String? = null,
    /** Tried in order, and only after every address of [url]'s host failed to connect; a file from one is checked like any other. */
    val mirrors: List<String> = emptyList(),
)

@Serializable
data class DownloadProgress(
    val doneFiles: Int,
    val totalFiles: Int,
    val doneBytes: Long,
    val totalBytes: Long?,
    val current: String?,
)

interface Downloader {
    /** Resumes partial files, verifies the hash, and skips files already present with the right hash. */
    suspend fun download(request: DownloadRequest): File

    fun downloadAll(requests: List<DownloadRequest>, parallelism: Int = 8): Flow<DownloadProgress>
}
