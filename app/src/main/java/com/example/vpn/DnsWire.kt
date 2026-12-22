package com.example.vpn

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress

/** Bounded DNS/TCP codec for a fixed A query. It does not claim to detect DNS leaks. */
internal object DnsWire {
    const val HOST = "example.com"
    const val MAX_REPLY = 16_384
    fun query(id: Int): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeShort(id); out.writeShort(0x0100); out.writeShort(1)
            repeat(3) { out.writeShort(0) }
            HOST.split('.').forEach { label -> out.writeByte(label.length); out.writeBytes(label) }
            out.writeByte(0); out.writeShort(1); out.writeShort(1)
        }
    }.toByteArray()

    fun answers(data: ByteArray, expectedId: Int): List<String> {
        require(data.size in 12..MAX_REPLY)
        fun word(at: Int): Int {
            require(at >= 0 && at + 2 <= data.size)
            return ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)
        }
        require(word(0) == expectedId)
        val flags = word(2)
        require(flags and 0x8000 != 0 && flags and 0x020f == 0) // response, not truncated, NOERROR
        require(word(4) == 1 && word(6) in 1..128)
        val expected = query(expectedId).copyOfRange(12, query(expectedId).size)
        require(data.size >= 12 + expected.size && data.copyOfRange(12, 12 + expected.size).contentEquals(expected))
        var position = 12 + expected.size
        fun skipName(start: Int): Int {
            var at = start
            var labels = 0
            while (true) {
                require(at < data.size && ++labels <= 128)
                val length = data[at].toInt() and 255
                if (length and 0xc0 == 0xc0) {
                    require(at + 1 < data.size && (word(at) and 0x3fff) < data.size)
                    return at + 2
                }
                require(length <= 63)
                at++
                if (length == 0) return at
                require(at + length <= data.size)
                at += length
            }
        }
        val ips = mutableListOf<String>()
        repeat(word(6)) {
            position = skipName(position)
            val type = word(position); val cls = word(position + 2); val length = word(position + 8)
            position += 10
            require(position + length <= data.size)
            if (cls == 1 && (type == 1 && length == 4 || type == 28 && length == 16)) {
                ips += InetAddress.getByAddress(data.copyOfRange(position, position + length)).hostAddress.orEmpty()
            }
            position += length
        }
        require(ips.isNotEmpty())
        return ips.distinct()
    }
}
