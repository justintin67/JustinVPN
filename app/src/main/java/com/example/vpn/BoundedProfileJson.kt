package com.example.vpn

import org.json.JSONObject

/** Unknown input is bounded before handing it to the platform's recursive JSON parser. */
internal object BoundedProfileJson {
    fun parse(text: String): JSONObject {
        require(text.length <= 8_192 && text.trim().let { it.startsWith('{') && it.endsWith('}') })
        var depth = 0
        var quote: Char? = null
        var escaped = false
        for (char in text) {
            if (quote != null) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == quote) quote = null
            } else when (char) {
                '"' -> quote = char
                '/', '#', '\'', '\\', '=', ';' -> throw IllegalArgumentException("Unexpected JSON token")
                '{', '[' -> require(++depth <= 4)
                '}', ']' -> require(--depth >= 0)
            }
        }
        require(quote == null && depth == 0)
        return JSONObject(text)
    }
}
