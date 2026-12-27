package com.example.vpn

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A local draft only. No account data, network call, or automatic sending. */
internal object SupportMail {
    const val ADDRESS = "justinecosys@gmail.com"
    const val SUBJECT = "JustinVPN Support"
    const val MAX_QUESTION_LENGTH = 2000

    enum class Result { OPENED, UNAVAILABLE, INVALID_QUESTION }

    /** Preserve the draft exactly as typed, apart from the standard mail line endings. */
    fun draftUri(question: String): String? {
        if (question.isBlank() || question.length > MAX_QUESTION_LENGTH) return null
        val body = question.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\r\n")
        return "mailto:$ADDRESS?subject=${encoded(SUBJECT)}&body=${encoded(body)}"
    }

    /** The opener delegates to Android ACTION_SENDTO; success only means handoff. */
    fun open(question: String, opener: (String) -> Unit): Result {
        val uri = draftUri(question) ?: return Result.INVALID_QUESTION
        return try {
            opener(uri)
            Result.OPENED
        } catch (_: RuntimeException) {
            // Includes ActivityNotFoundException, SecurityException and inaccessible handlers.
            // Never log a URI that contains a user's question.
            Result.UNAVAILABLE
        }
    }

    private fun encoded(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20").replace("*", "%2A")
}
