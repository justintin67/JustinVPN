package com.example.vpn

internal object ImportedTlsSettings {
    private val uuid = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val host = Regex("[A-Za-z0-9.:-]{1,253}")
    private val escapedHttp11 = Regex("http%(?:25){0,32}2f1\\.1", RegexOption.IGNORE_CASE)
    private val absolutePath = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val fingerprints = setOf("chrome", "firefox", "safari", "ios", "android", "edge",
        "360", "qq", "random", "randomized")
    val vmessCiphers = setOf("auto", "aes-128-gcm", "chacha20-poly1305")

    fun isValidId(value: String): Boolean = uuid.matches(value)

    fun host(value: String): String {
        require(host.matches(value) && value.any { it.isLetterOrDigit() })
        return value
    }

    fun path(value: String): String {
        require(value.length <= 2048 && !value.startsWith("//") &&
            !absolutePath.containsMatchIn(value) && value.none { it.isISOControl() || it == '\\' })
        return if (value.startsWith('/')) value else "/" + value
    }

    fun fingerprint(value: String): String = value.lowercase().ifBlank { "chrome" }.also {
        require(it in fingerprints)
    }

    fun alpn(value: String, transport: String): String {
        if (value.isBlank()) return ""
        require(value.length <= 128)
        // Some share lists encode the slash multiple times. Match only this known token.
        val protocols = value.lowercase().split(',').map { token ->
            val normalized = token.trim()
            if (escapedHttp11.matches(normalized)) "http/1.1" else normalized
        }.distinct()
        require(protocols.all { it in setOf("http/1.1", "h2", "h3") })
        val allowed = when (transport) {
            "ws" -> setOf("http/1.1")
            "grpc" -> setOf("h2")
            "xhttp" -> setOf("http/1.1", "h2", "h3")
            else -> setOf("http/1.1", "h2")
        }
        val selected = protocols.filter { it in allowed }
        require(selected.isNotEmpty())
        return selected.joinToString(",")
    }

    fun certificateCheckEnabled(value: String?): Boolean =
        value.isNullOrBlank() || value.equals("false", true) || value == "0"
}
