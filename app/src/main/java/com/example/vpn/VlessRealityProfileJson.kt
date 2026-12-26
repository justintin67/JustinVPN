package com.example.vpn

/**
 * Serializes VlessRealityProfile for transport through an Android Intent.
 *
 * This JSON is an internal transport representation, not an Xray config.
 * The parser remains self-contained for ordinary JVM unit tests.
 */
object VlessRealityProfileJson {

    fun encode(profile: VlessRealityProfile): String {
        return buildString {
            append('{')
            appendJsonField("uuid", profile.uuid)
            append(',')
            appendJsonField("address", profile.address)
            append(',')
            appendJsonField("port", profile.port.toString(), raw = true)
            append(',')
            appendJsonField("fingerprint", profile.fingerprint)
            append(',')
            appendJsonField("flow", profile.flow)
            append(',')
            appendJsonField("publicKey", profile.publicKey)
            append(',')
            appendJsonField("shortId", profile.shortId)
            append(',')
            appendJsonField("serverName", profile.serverName)
            append(',')
            appendJsonField("spiderX", profile.spiderX)
            append(',')
            appendJsonField("transport", profile.transport)
            append(',')
            appendJsonField("xhttpMode", profile.xhttpMode)
            append(',')
            appendJsonField("xhttpPath", profile.xhttpPath)
            append(',')
            appendJsonField("xhttpHost", profile.xhttpHost)
            append(',')
            appendJsonField("xPaddingBytes", profile.xPaddingBytes)
            append(',')
            appendJsonField("grpcServiceName", profile.grpcServiceName)
            append(',')
            appendJsonField("grpcAuthority", profile.grpcAuthority)
            append(',')
            appendJsonField("grpcMultiMode", profile.grpcMultiMode.toString())
            append(',')
            appendJsonField("policyConflict", profile.policyConflict.toString())
            append(',')
            profile.managedRegion?.let {
                appendJsonField("managedRegion", it)
                append(',')
            }
            appendJsonField("label", profile.label)
            append(',')
            appendJsonField("protocol", profile.protocol.name)
            append(',')
            appendJsonField("security", profile.security.name)
            append(',')
            appendJsonField("wsPath", profile.wsPath)
            append(',')
            appendJsonField("wsHost", profile.wsHost)
            append(',')
            appendJsonField("tlsAlpn", profile.tlsAlpn)
            append(',')
            appendJsonField("vmessCipher", profile.vmessCipher)
            append(',')
            appendJsonField("xhttpTuning", profile.xhttpTuning)
            append(',')
            appendJsonField("vlessEncryption", profile.vlessEncryption)
            append('}')
        }
    }

    fun decode(json: String): VlessRealityProfile {
        val parser = Parser(json)

        return VlessRealityProfile(
            uuid = parser.string("uuid"),
            address = parser.string("address"),
            port = parser.integer("port"),
            fingerprint = parser.string("fingerprint"),
            flow = parser.string("flow"),
            publicKey = parser.string("publicKey"),
            shortId = parser.string("shortId"),
            serverName = parser.string("serverName"),
            spiderX = parser.string("spiderX"),
            transport = parser.optionalString("transport", "tcp"),
            xhttpMode = parser.optionalString("xhttpMode", "auto"),
            xhttpPath = parser.optionalString("xhttpPath", ""),
            xhttpHost = parser.optionalString("xhttpHost", ""),
            xPaddingBytes = parser.optionalString("xPaddingBytes", ""),
            grpcServiceName = parser.optionalString("grpcServiceName", ""),
            grpcAuthority = parser.optionalString("grpcAuthority", ""),
            grpcMultiMode = parser.optionalString("grpcMultiMode", "false").toBoolean(),
            policyConflict = parser.optionalString("policyConflict", "false").toBoolean(),
            managedRegion = parser.optionalString("managedRegion", "").takeIf { it == "ES" || it == "SE" },
            label = SubscriptionDisplayText.sanitize(parser.optionalString("label", "")),
            protocol = OutboundProtocol.valueOf(parser.optionalString("protocol", "VLESS")),
            security = StreamSecurity.valueOf(parser.optionalString("security", "REALITY")),
            wsPath = parser.optionalString("wsPath", ""),
            wsHost = parser.optionalString("wsHost", ""),
            tlsAlpn = parser.optionalString("tlsAlpn", ""),
            vmessCipher = parser.optionalString("vmessCipher", "auto"),
            xhttpTuning = parser.optionalString("xhttpTuning", ""),
            vlessEncryption = parser.optionalString("vlessEncryption", "none")
        )
    }

    private fun StringBuilder.appendJsonField(
        name: String,
        value: String,
        raw: Boolean = false
    ) {
        append('"')
        append(escape(name))
        append("\":")
        if (raw) {
            append(value)
        } else {
            append('"')
            append(escape(value))
            append('"')
        }
    }

    private fun escape(value: String): String {
        return buildString(value.length + 8) {
            for (char in value) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (char.code < 0x20) {
                            append("\\u")
                            append(char.code.toString(16).padStart(4, '0'))
                        } else {
                            append(char)
                        }
                    }
                }
            }
        }
    }

    private class Parser(private val source: String) {
        private val values: MutableMap<String, String> = linkedMapOf()
        private var position = 0

        init {
            parseObject()
        }

        fun string(name: String): String {
            return values[name]
                ?: throw IllegalArgumentException("JSON field is missing: $name")
        }

        fun optionalString(name: String, default: String): String {
            return values[name] ?: default
        }

        fun integer(name: String): Int {
            val value = string(name)
            return value.toIntOrNull()
                ?: throw IllegalArgumentException("JSON field is not an integer: $name")
        }

        private fun parseObject() {
            skipWhitespace()
            expect('{')
            skipWhitespace()

            if (peek() == '}') {
                position++
                return
            }

            while (true) {
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()

                val value = if (peek() == '"') {
                    parseString()
                } else {
                    parseNumber()
                }

                values[key] = value
                skipWhitespace()

                when (peek()) {
                    ',' -> {
                        position++
                        skipWhitespace()
                    }
                    '}' -> {
                        position++
                        return
                    }
                    else -> throw IllegalArgumentException(
                        "Invalid JSON object at position $position"
                    )
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val result = StringBuilder()

            while (position < source.length) {
                when (val char = source[position++]) {
                    '"' -> return result.toString()
                    '\\' -> {
                        if (position >= source.length) {
                            throw IllegalArgumentException(
                                "Invalid JSON escape at end of input"
                            )
                        }

                        when (val escaped = source[position++]) {
                            '"', '\\', '/' -> result.append(escaped)
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000C')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> {
                                if (position + 4 > source.length) {
                                    throw IllegalArgumentException(
                                        "Invalid JSON unicode escape"
                                    )
                                }
                                val hex = source.substring(position, position + 4)
                                result.append(
                                    hex.toIntOrNull(16)?.toChar()
                                        ?: throw IllegalArgumentException(
                                            "Invalid JSON unicode escape"
                                        )
                                )
                                position += 4
                            }
                            else -> throw IllegalArgumentException(
                                "Invalid JSON escape: \\$escaped"
                            )
                        }
                    }
                    else -> result.append(char)
                }
            }

            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNumber(): String {
            val start = position
            while (
                position < source.length &&
                source[position] !in ",} \t\r\n"
            ) {
                position++
            }

            if (start == position) {
                throw IllegalArgumentException(
                    "JSON value is missing at position $position"
                )
            }

            return source.substring(start, position)
        }

        private fun skipWhitespace() {
            while (position < source.length && source[position].isWhitespace()) {
                position++
            }
        }

        private fun expect(expected: Char) {
            if (peek() != expected) {
                throw IllegalArgumentException(
                    "Expected '$expected' at position $position"
                )
            }
            position++
        }

        private fun peek(): Char {
            if (position >= source.length) {
                throw IllegalArgumentException("Unexpected end of JSON")
            }
            return source[position]
        }
    }
}
