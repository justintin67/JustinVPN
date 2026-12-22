package com.example.vpn

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Do not serialize exception messages/causes: URI, JSON and native errors may contain credentials. */
object SafeDiagnostics {
    fun failureReason(error: Throwable): String = when (error) {
        is UnknownHostException -> "DNS"
        is SSLException -> "TLS"
        is InterruptedIOException -> "TIMEOUT_OR_INTERRUPTED"
        is IOException -> "IO"
        is IllegalArgumentException -> "INVALID_DATA"
        else -> "INTERNAL"
    }
}
