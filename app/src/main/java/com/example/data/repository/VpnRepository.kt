package com.example.data.repository

import com.example.data.model.EndpointPing
import com.example.data.model.LeakTestResult
import com.example.data.model.ServerCategory
import com.example.data.model.VpnServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class VpnRepository {

    private val initialServers = listOf(
        VpnServer(
            id = "us-east",
            city = "New York",
            country = "United States",
            flagEmoji = "🇺🇸",
            ipAddress = "192.0.2.1",
            pingMs = 24,
            loadPercent = 42,
            categories = listOf(ServerCategory.ALL, ServerCategory.RECOMMENDED, ServerCategory.STREAMING)
        ),
        VpnServer(
            id = "us-west",
            city = "Los Angeles",
            country = "United States",
            flagEmoji = "🇺🇸",
            ipAddress = "192.0.2.2",
            pingMs = 38,
            loadPercent = 55,
            categories = listOf(ServerCategory.ALL, ServerCategory.STREAMING, ServerCategory.P2P)
        ),
        VpnServer(
            id = "uk-lon",
            city = "London",
            country = "United Kingdom",
            flagEmoji = "🇬🇧",
            ipAddress = "192.0.2.3",
            pingMs = 31,
            loadPercent = 38,
            categories = listOf(ServerCategory.ALL, ServerCategory.RECOMMENDED, ServerCategory.STREAMING)
        ),
        VpnServer(
            id = "de-fra",
            city = "Frankfurt",
            country = "Germany",
            flagEmoji = "🇩🇪",
            ipAddress = "192.0.2.4",
            pingMs = 28,
            loadPercent = 49,
            categories = listOf(ServerCategory.ALL, ServerCategory.RECOMMENDED, ServerCategory.P2P)
        ),
        VpnServer(
            id = "jp-tyo",
            city = "Tokyo",
            country = "Japan",
            flagEmoji = "🇯🇵",
            ipAddress = "192.0.2.5",
            pingMs = 64,
            loadPercent = 61,
            categories = listOf(ServerCategory.ALL, ServerCategory.STREAMING)
        ),
        VpnServer(
            id = "sg-sin",
            city = "Singapore",
            country = "Singapore",
            flagEmoji = "🇸🇬",
            ipAddress = "192.0.2.6",
            pingMs = 52,
            loadPercent = 34,
            categories = listOf(ServerCategory.ALL, ServerCategory.RECOMMENDED, ServerCategory.P2P)
        ),
        VpnServer(
            id = "ca-tor",
            city = "Toronto",
            country = "Canada",
            flagEmoji = "🇨🇦",
            ipAddress = "192.0.2.7",
            pingMs = 29,
            loadPercent = 45,
            categories = listOf(ServerCategory.ALL, ServerCategory.STREAMING)
        ),
        VpnServer(
            id = "au-syd",
            city = "Sydney",
            country = "Australia",
            flagEmoji = "🇦🇺",
            ipAddress = "192.0.2.8",
            pingMs = 112,
            loadPercent = 29,
            categories = listOf(ServerCategory.ALL, ServerCategory.P2P)
        ),
        VpnServer(
            id = "ch-zur",
            city = "Zurich",
            country = "Switzerland",
            flagEmoji = "🇨🇭",
            ipAddress = "192.0.2.9",
            pingMs = 35,
            loadPercent = 22,
            categories = listOf(ServerCategory.ALL, ServerCategory.PRIVACY, ServerCategory.RECOMMENDED)
        ),
        VpnServer(
            id = "nl-ams",
            city = "Amsterdam",
            country = "Netherlands",
            flagEmoji = "🇳🇱",
            ipAddress = "192.0.2.10",
            pingMs = 26,
            loadPercent = 51,
            categories = listOf(ServerCategory.ALL, ServerCategory.P2P, ServerCategory.PRIVACY)
        ),
        VpnServer(
            id = "se-sto",
            city = "Stockholm",
            country = "Sweden",
            flagEmoji = "🇸🇪",
            ipAddress = "192.0.2.11",
            pingMs = 41,
            loadPercent = 18,
            categories = listOf(ServerCategory.ALL, ServerCategory.PRIVACY)
        ),
        VpnServer(
            id = "fr-par",
            city = "Paris",
            country = "France",
            flagEmoji = "🇫🇷",
            ipAddress = "192.0.2.12",
            pingMs = 33,
            loadPercent = 40,
            categories = listOf(ServerCategory.ALL, ServerCategory.STREAMING)
        )
    )

    private val _servers = MutableStateFlow(initialServers)
    val servers: StateFlow<List<VpnServer>> = _servers.asStateFlow()

    fun toggleFavorite(serverId: String) {
        _servers.update { list ->
            list.map {
                if (it.id == serverId) it.copy(isFavorite = !it.isFavorite) else it
            }
        }
    }

    fun getFastestServer(): VpnServer {
        return _servers.value.minByOrNull { it.pingMs } ?: _servers.value.first()
    }

    fun getEndpointsForDiagnostics(): List<EndpointPing> {
        return listOf(
            EndpointPing("Google Anycast", "8.8.8.8", 18, "Optimal"),
            EndpointPing("Cloudflare Edge", "1.1.1.1", 14, "Optimal"),
            EndpointPing("AWS us-east-1", "ec2.us-east-1.amazonaws.com", 22, "Good"),
            EndpointPing("Quad9 Secure DNS", "9.9.9.9", 25, "Good"),
            EndpointPing("Microsoft Azure EU", "portal.azure.com", 36, "Good")
        )
    }

    fun getLeakCheckResults(): List<LeakTestResult> {
        return listOf(
            LeakTestResult("IPv4 Protection", "—", "Not checked", false),
            LeakTestResult("DNS Leak Status", "—", "Not checked", false),
            LeakTestResult("WebRTC Status", "—", "Not checked", false),
            LeakTestResult("IPv6 Traffic", "—", "Not checked", false)
        )
    }
}
