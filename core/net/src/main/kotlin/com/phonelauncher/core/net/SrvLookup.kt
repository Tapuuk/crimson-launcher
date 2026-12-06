package com.phonelauncher.core.net

import android.net.DnsResolver
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Looks up the SRV records of a DNS name; empty when there are none or the lookup fails. */
internal fun interface SrvLookup {
    suspend fun lookup(name: String): List<SrvRecord>
}

/** The system resolver on API 29+, which has a raw query; nothing below that. */
internal object PlatformSrvLookup : SrvLookup {
    private const val TIMEOUT_MS = 3_000L

    override suspend fun lookup(name: String): List<SrvRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val answer = runCatching { withTimeoutOrNull(TIMEOUT_MS) { query(name) } }.getOrNull() ?: return emptyList()
        return DnsMessage.decodeSrv(answer)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun query(name: String): ByteArray? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        DnsResolver.getInstance().rawQuery(
            null, DnsMessage.encodeQuery(name, DnsMessage.TYPE_SRV), DnsResolver.FLAG_EMPTY, Runnable::run, signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) { if (cont.isActive) cont.resume(answer) }
                override fun onError(error: DnsResolver.DnsException) { if (cont.isActive) cont.resume(null) }
            },
        )
    }
}
