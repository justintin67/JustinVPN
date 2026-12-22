package com.example.vpn

import okio.ByteString.Companion.decodeBase64

/** A bounded subset of the VLESS Encryption grammar supported by the bundled core. */
internal object VlessEncryption {
    fun canonicalize(value: String): String {
        if (value.isEmpty() || value.equals("none", true)) return "none"
        require(value.length <= 2_048) { "Invalid VLESS encryption" }
        val parts = value.split('.')
        require(parts.size in 4..10 && parts[0] == "mlkem768x25519plus" &&
            parts[1] in setOf("native", "xorpub", "random") &&
            parts[2] in setOf("1rtt", "0rtt")) { "Unsupported VLESS encryption" }
        // This stage supports one origin key. Nested relays and arbitrary padding are not imported.
        val key = parts.last()
        require(key.length in setOf(43, 1579) && key.all {
            it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-'
        } && key.decodeBase64()?.size in setOf(32, 1184)) { "Invalid VLESS encryption key" }
        val padding = parts.subList(3, parts.lastIndex)
        require(padding.isEmpty() || padding.size % 2 == 1) { "Invalid VLESS encryption padding" }
        for ((index, block) in padding.withIndex()) {
            val numbers = block.split('-').map { it.toIntOrNull() }
            require(numbers.size == 3 && numbers.all { it != null }) { "Invalid VLESS encryption padding" }
            val probability = numbers[0]!!
            val min = numbers[1]!!
            val max = numbers[2]!!
            require(probability in 0..100 && min >= 0 && min <= max &&
                max <= (if (index % 2 == 0) 4_096 else 1_000) &&
                (index != 0 || probability == 100 && min > 0)) { "Invalid VLESS encryption padding" }
        }
        return value
    }

    fun isValid(value: String): Boolean = runCatching { canonicalize(value) }.isSuccess
}
