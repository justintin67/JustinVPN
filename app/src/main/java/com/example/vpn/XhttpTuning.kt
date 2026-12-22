package com.example.vpn

import org.json.JSONObject

/** Transport-only options; nested streams, arbitrary headers and routing remain prohibited. */
internal object XhttpTuning {
    private const val DEFAULT_MODE = "auto"
    private val modes = setOf(DEFAULT_MODE, "packet-up", "stream-up", "stream-one")
    private val rangeLimits = linkedMapOf(
        "xPaddingBytes" to 16_384, "scMaxEachPostBytes" to 4_194_304,
        "scMinPostsIntervalMs" to 60_000, "scStreamUpServerSecs" to 1_800,
        "uplinkChunkSize" to 16_384, "sessionIDLength" to 64
    )
    private val muxLimits = linkedMapOf(
        "maxConcurrency" to 128, "maxConnections" to 64, "cMaxReuseTimes" to 10_000,
        "hMaxRequestTimes" to 10_000, "hMaxReusableSecs" to 3_600, "hKeepAlivePeriod" to 600
    )
    private val enums = linkedMapOf(
        "uplinkHTTPMethod" to setOf("POST", "PUT", "PATCH", "GET"),
        "xPaddingPlacement" to setOf("queryInHeader", "cookie", "header", "query"),
        "xPaddingMethod" to setOf("repeat-x", "tokenish"),
        "sessionIDPlacement" to setOf("path", "cookie", "header", "query"),
        "seqPlacement" to setOf("path", "cookie", "header", "query"),
        "uplinkDataPlacement" to setOf("auto", "body", "cookie", "header")
    )
    private val flags = setOf("noGRPCHeader", "noSSEHeader", "xPaddingObfsMode")
    private val keys = setOf("xPaddingKey", "xPaddingHeader", "sessionIDKey", "seqKey", "uplinkDataKey")
    private val token = Regex("[A-Za-z0-9_-]{1,64}")
    private val reservedHeaders = setOf("host", "content-length", "transfer-encoding", "connection",
        "upgrade", "te", "trailer", "authorization", "proxy-authorization", "content-type")
    private val sessionTables = mapOf("ALPHABET" to 26, "Alphabet" to 52, "BASE36" to 36,
        "Base62" to 62, "HEX" to 16, "alphabet" to 26, "base36" to 36, "hex" to 16, "number" to 10)

    fun supportsMode(mode: String): Boolean = mode.isEmpty() || mode in modes

    fun canonicalize(value: String, outerMode: String = DEFAULT_MODE): String {
        val mode = outerMode.ifEmpty { DEFAULT_MODE }
        require(mode in modes) { "Unsupported XHTTP mode" }
        if (value.isBlank()) return ""
        val input = BoundedProfileJson.parse(value)
        // 3x-ui emits both canonical Xray fields and compatibility aliases.
        // Accept either spelling only when they agree; preserve strict validation.
        for ((alias, canonical) in mapOf(
            "sessionPlacement" to "sessionIDPlacement",
            "sessionKey" to "sessionIDKey"
        )) {
            if (!input.has(alias)) continue
            val aliasValue = input.get(alias)
            if (input.has(canonical)) {
                require(input.get(canonical) == aliasValue) { "Conflicting XHTTP session options" }
            } else {
                input.put(canonical, aliasValue)
            }
            input.remove(alias)
        }
        val result = JSONObject()
        val allowed = rangeLimits.keys + enums.keys + flags + keys +
            setOf("mode", "scMaxBufferedPosts", "xmux", "sessionIDTable")
        require(input.keys().asSequence().all { it in allowed }) { "Unsupported XHTTP option" }
        if (input.has("mode")) require(input.get("mode") == mode) { "Conflicting XHTTP mode" }

        for ((name, limit) in rangeLimits) {
            if (!input.has(name)) continue
            val min = when (name) {
                "xPaddingBytes" -> 1
                "uplinkChunkSize" -> 64
                "sessionIDLength" -> 1
                else -> 0
            }
            result.put(name, range(input.get(name), limit, min))
        }
        for (name in flags) if (input.has(name)) {
            result.put(name, input.get(name) as? Boolean ?: error("Invalid XHTTP flag"))
        }
        for ((name, allowedValues) in enums) if (input.has(name)) {
            val raw = input.get(name) as? String ?: error("Invalid XHTTP option")
            val normalized = if (name == "uplinkHTTPMethod") raw.uppercase(java.util.Locale.ROOT) else raw
            require(normalized in allowedValues) { "Unsupported XHTTP option value" }
            result.put(name, normalized)
        }
        for (name in keys) if (input.has(name)) {
            val key = input.get(name) as? String ?: error("Invalid XHTTP key")
            require(token.matches(key) && key.lowercase(java.util.Locale.ROOT) !in reservedHeaders) {
                "Invalid XHTTP key"
            }
            result.put(name, key)
        }
        if (input.has("scMaxBufferedPosts")) {
            result.put("scMaxBufferedPosts", integer(input.get("scMaxBufferedPosts"), 128))
        }
        if (input.has("xmux")) {
            val mux = input.getJSONObject("xmux")
            require(mux.keys().asSequence().all { it in muxLimits })
            val output = JSONObject()
            for ((name, limit) in muxLimits) if (mux.has(name)) {
                output.put(name, if (name == "hKeepAlivePeriod") integer(mux.get(name), limit)
                    else range(mux.get(name), limit))
            }
            require(upper(output.opt("maxConcurrency")) == 0 || upper(output.opt("maxConnections")) == 0) {
                "Conflicting XHTTP mux limits"
            }
            result.put("xmux", output)
        }

        val method = result.optString("uplinkHTTPMethod", "POST")
        val placement = result.optString("uplinkDataPlacement", "body")
        if (method == "GET" || placement in setOf("header", "cookie")) {
            require(mode == "packet-up") { "XHTTP requires packet-up mode" }
        }
        if (method == "GET") require(placement in setOf("header", "cookie")) {
            "GET uplink requires explicit header or cookie data"
        }
        // Avoid multiple protocol fields overwriting each other in one header/cookie/query.
        val carriers = mutableSetOf<String>()
        fun carrier(placement: String, key: String) {
            if (placement == "path" || placement == "body" || placement == "auto") return
            val normalizedKey = if (placement == "header") key.lowercase(java.util.Locale.ROOT) else key
            require(carriers.add("$placement:$normalizedKey")) { "Conflicting XHTTP keys" }
        }
        carrier(result.optString("sessionIDPlacement", "path"), result.optString("sessionIDKey",
            if (result.optString("sessionIDPlacement") == "header") "X-Session" else "x_session"))
        carrier(result.optString("seqPlacement", "path"), result.optString("seqKey",
            if (result.optString("seqPlacement") == "header") "X-Seq" else "x_seq"))
        carrier(placement, result.optString("uplinkDataKey", if (placement == "header") "X-Data" else "x_data"))
        if (result.optBoolean("xPaddingObfsMode")) {
            val paddingPlacement = result.optString("xPaddingPlacement", "queryInHeader")
            carrier(if (paddingPlacement == "queryInHeader") "header" else paddingPlacement,
                if (paddingPlacement in setOf("header", "queryInHeader"))
                    result.optString("xPaddingHeader", "X-Padding") else result.optString("xPaddingKey", "x_padding"))
        }
        if (input.has("sessionIDTable")) {
            val table = input.get("sessionIDTable") as? String ?: error("Invalid XHTTP session table")
            val alphabetSize = sessionTables[table] ?: run {
                require(token.matches(table) && table.toSet().size == table.length) { "Invalid XHTTP session table" }
                table.length
            }
            require(alphabetSize >= 2 && result.has("sessionIDLength")) { "XHTTP session length is required" }
            // The core requires at least 2^31 possible session IDs. Bound work to 64 characters.
            val n = lower(result.get("sessionIDLength"))
            require(java.math.BigInteger.valueOf(alphabetSize.toLong()).pow(n) >=
                java.math.BigInteger.ONE.shiftLeft(31)) { "XHTTP session ID space is too small" }
            result.put("sessionIDTable", table)
        } else require(!input.has("sessionIDLength")) { "XHTTP session table is required" }
        return if (result.length() == 0) "" else result.toString()
    }

    fun config(value: String, padding: String, mode: String = DEFAULT_MODE): JSONObject? {
        val checked = canonicalize(value, mode)
        val result = if (checked.isEmpty()) JSONObject() else JSONObject(checked)
        if (padding.isNotBlank()) {
            val normalized = range(padding, rangeLimits.getValue("xPaddingBytes"), 1)
            require(!result.has("xPaddingBytes") || result.get("xPaddingBytes") == normalized) {
                "Conflicting XHTTP padding"
            }
            result.put("xPaddingBytes", normalized)
        }
        return result.takeIf { it.length() > 0 }
    }

    fun validatePadding(value: String): Boolean =
        value.isBlank() || runCatching { range(value, rangeLimits.getValue("xPaddingBytes"), 1); true }.getOrDefault(false)

    private fun integer(value: Any, max: Int, min: Int = 0): Int {
        val n = value as? Number ?: throw IllegalArgumentException("Invalid XHTTP integer")
        val int = n.toInt()
        require(int in min..max && n.toDouble() == int.toDouble())
        return int
    }

    private fun lower(value: Any?): Int = when (value) {
        null -> 0
        is Number -> value.toInt()
        is String -> value.substringBefore('-').toInt()
        else -> error("Invalid XHTTP range")
    }

    private fun upper(value: Any?): Int = when (value) {
        null -> 0
        is Number -> value.toInt()
        is String -> value.substringAfterLast('-').toInt()
        else -> error("Invalid XHTTP range")
    }

    private fun range(value: Any, max: Int, min: Int = 0): Any {
        if (value is Number) return integer(value, max, min)
        require(value is String && value.length <= 19)
        val parts = value.split('-')
        val nums = parts.map { it.toIntOrNull() }
        require(nums.size in 1..2 && nums.all { it != null && it in min..max } &&
            nums.first()!! <= nums.last()!!)
        return if (nums.size == 1) nums.single()!! else nums.joinToString("-")
    }
}
