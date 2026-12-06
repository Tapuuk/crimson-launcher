package com.phonelauncher.app.debug

import android.content.Context
import com.phonelauncher.app.di.DownloaderWrapper
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Holds each download back by the milliseconds written in `files/debug-download-delay-ms`, so races
 * with a running download can be reproduced on a device. The emulator's network speed setting doesn't
 * throttle downloads. Without the file, downloads run untouched.
 */
class SlowDownloads(private val real: Downloader, private val flag: File) : Downloader {
    override suspend fun download(request: DownloadRequest): File {
        pause()
        return real.download(request)
    }

    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = flow {
        pause()
        emitAll(real.downloadAll(requests, parallelism))
    }

    private suspend fun pause() {
        val ms = withContext(Dispatchers.IO) { flag.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() } ?: return
        delay(ms)
    }
}

@Module
@InstallIn(SingletonComponent::class)
object SlowDownloadsModule {
    @Provides
    fun downloaderWrapper(@ApplicationContext context: Context): DownloaderWrapper =
        DownloaderWrapper { SlowDownloads(it, File(context.filesDir, "debug-download-delay-ms")) }
}
