package com.phonelauncher.core.net

import com.phonelauncher.core.model.FailureKind
import com.phonelauncher.core.model.HostUnreachableException
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * [HostUnreachableException] when this failed while connecting to [host] (every address of it was tried), so the
 * caller can try a mirror; this one unchanged when it failed after a connection was made, or for any other reason.
 */
fun IOException.asUnreachable(host: String): IOException {
    if (this is HostUnreachableException) return this
    val kind = when {
        this is UnknownHostException -> FailureKind.DNS
        this is SocketTimeoutException && message?.startsWith("failed to connect") == true -> FailureKind.TIMEOUT
        this is ConnectException || this is NoRouteToHostException -> FailureKind.UNREACHABLE
        this is SSLException && message?.contains("handshake", ignoreCase = true) == true -> FailureKind.TLS
        else -> return this
    }
    return HostUnreachableException(host, kind, this)
}

/** How a failure that happened while talking to a host reads to the user; null when it isn't a network trouble. */
fun Throwable.networkKind(): FailureKind? = generateSequence(this) { it.cause }.firstNotNullOfOrNull { t ->
    when (t) {
        is HostUnreachableException -> t.kind
        is UnknownHostException -> FailureKind.DNS
        is SocketTimeoutException -> FailureKind.TIMEOUT
        is ConnectException, is NoRouteToHostException -> FailureKind.UNREACHABLE
        is SSLException -> FailureKind.TLS
        is EOFException, is SocketException -> FailureKind.RESET
        else -> null
    }
}

/** The host a failure names, when it came from a connect failure or an HTTP status. */
fun Throwable.networkHost(): String? = generateSequence(this) { it.cause }.firstNotNullOfOrNull { t ->
    when (t) {
        is HostUnreachableException -> t.host
        is HttpStatusException -> runCatching { java.net.URI(t.url).host }.getOrNull()
        is com.phonelauncher.core.model.BlockedHostException -> t.host
        else -> null
    }
}

/** One short phrase for a log line. */
fun Throwable.briefReason(): String = when (val e = this) {
    is HostUnreachableException -> "${e.kind.name.lowercase()} connecting to ${e.host}"
    is HttpStatusException -> "HTTP ${e.code}"
    else -> "${e.javaClass.simpleName}: ${e.message.orEmpty().lineSequence().firstOrNull().orEmpty().take(120)}"
}
