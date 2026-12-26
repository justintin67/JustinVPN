package com.example.data.repository

import com.example.data.model.VpnServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class VpnRepository {

    // Retained for the legacy picker. Only real subscriptions supply connection candidates.
    private val _servers = MutableStateFlow<List<VpnServer>>(emptyList())
    val servers: StateFlow<List<VpnServer>> = _servers.asStateFlow()

    fun toggleFavorite(serverId: String) {
        _servers.update { list ->
            list.map {
                if (it.id == serverId) it.copy(isFavorite = !it.isFavorite) else it
            }
        }
    }
}
