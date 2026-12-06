package com.phonelauncher.app

import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import java.io.IOException

/** For screens that never download in the test. */
object NoDownloads : Downloader {
    override suspend fun download(request: DownloadRequest): File = throw IOException("no network in tests")
    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = flow { throw IOException("no network in tests") }
}
