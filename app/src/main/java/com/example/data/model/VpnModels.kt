package com.example.data.model

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    NATIVE_FAILED
}

enum class ServerCategory(val label: String) {
    ALL("All Servers"),
    RECOMMENDED("Recommended"),
    STREAMING("Streaming"),
    P2P("P2P / Torrent"),
    PRIVACY("Double VPN")
}

enum class VpnProtocol(val displayName: String, val description: String) {
    WIREGUARD("WireGuard", "Modern, ultrafast, minimal latency"),
    OPENVPN_UDP("OpenVPN (UDP)", "Maximum speed for media & gaming"),
    OPENVPN_TCP("OpenVPN (TCP)", "Best for bypassing strict firewalls"),
    IKEV2("IKEv2 / IPsec", "Fast reconnect when switching networks")
}

enum class DnsOption(val title: String, val primaryIp: String, val description: String) {
    CLOUDFLARE("Cloudflare 1.1.1.1", "1.1.1.1", "Privacy-first with ultra-low latency"),
    GOOGLE("Google Public DNS", "8.8.8.8", "Fast, reliable global anycast routing"),
    ADGUARD("AdGuard DNS", "94.140.14.14", "Blocks ads, malicious domains & trackers"),
    QUAD9("Quad9 DNS", "9.9.9.9", "Enhanced malware and phishing protection")
}

data class VpnServer(
    val id: String,
    val city: String,
    val country: String,
    val flagEmoji: String,
    val ipAddress: String,
    val pingMs: Int,
    val loadPercent: Int,
    val categories: List<ServerCategory> = listOf(ServerCategory.ALL),
    val isFavorite: Boolean = false
)

data class EndpointPing(
    val name: String,
    val host: String,
    val pingMs: Int,
    val status: String
)

data class LeakTestResult(
    val title: String,
    val detectedIp: String,
    val statusText: String,
    val isSecure: Boolean,
    val isChecked: Boolean = false
)
