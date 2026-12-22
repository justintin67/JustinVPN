package com.example.vpn

import java.net.InetAddress
import java.net.UnknownHostException

/** Resolves public sources once. The caller must pass the verified address to the socket/core. */
internal object PublicEndpoint {
    fun resolve(host: String): List<InetAddress> = verified(InetAddress.getAllByName(host).toList())

    fun tunnelAddress(host: String): String {
        if (!allowsHost(host)) throw UnknownHostException("VPN endpoint is not public")
        val addresses = resolve(host)
        return (addresses.find { it.address.size == 4 } ?: addresses.first()).hostAddress
            ?: throw UnknownHostException("VPN endpoint is unavailable")
    }

    fun verified(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty() || addresses.any { !isPublic(it.address) }) {
            throw UnknownHostException("Subscription endpoint is not public")
        }
        return addresses
    }

    fun allowsHost(host: String): Boolean {
        val name = host.lowercase().removeSurrounding("[", "]").trimEnd('.')
        if (name.contains(':')) {
            if (name.contains('%')) return false
            return runCatching { isPublic(InetAddress.getByName(name).address) }.getOrDefault(false)
        }
        if (name.all { it.isDigit() || it == '.' }) {
            val octets = name.split('.').map { it.toIntOrNull() }
            return octets.size == 4 && octets.all { it != null && it in 0..255 } &&
                isPublic(octets.map { it!!.toByte() }.toByteArray())
        }
        return name.contains('.') && name.length <= 253 &&
            !name.endsWith(".localhost") && !name.endsWith(".local") &&
            !name.endsWith(".internal") && !name.endsWith(".home.arpa")
    }

    private fun isPublic(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        val c = bytes[2].toInt() and 255
        if (bytes.size == 4) {
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && b == 168) &&
                !(a == 192 && b == 0 && c in setOf(0, 2)) &&
                !(a == 198 && b in setOf(18, 19)) && !(a == 198 && b == 51 && c == 100) &&
                !(a == 203 && b == 0 && c == 113)
        }
        // Global unicast only. No mapped, compatible, transition or documentation ranges.
        if (bytes.size != 16 || a !in 0x20..0x3f) return false
        val d = bytes[3].toInt() and 255
        return !(a == 0x20 && b == 0x02) && !(a == 0x20 && b == 0x01 &&
            (c < 2 || (c == 0x0d && d == 0xb8)))
    }
}
