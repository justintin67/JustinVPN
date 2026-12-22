package com.example.vpn

import java.net.URLEncoder

internal enum class ManualTransport(val wireName: String, val title: String) {
    TCP("tcp", "TCP"), XHTTP("xhttp", "XHTTP"), GRPC("grpc", "gRPC")
}

internal class ManualVlessInput(
    private val transport: ManualTransport,
    private val uuid: String,
    private val address: String,
    private val port: String,
    private val publicKey: String,
    private val serverName: String,
    private val shortId: String,
    private val fingerprint: String,
    private val flow: String,
    private val path: String,
    private val host: String,
    private val mode: String,
    private val serviceName: String,
    private val authority: String,
    private val multiMode: Boolean,
    private val spiderX: String = "",
    private val padding: String = ""
) {
    fun shareLink(): String {
        val hostname = address.trim().removeSurrounding("[", "]")
        val hostPart = if (':' in hostname) "[$hostname]" else hostname
        val fields = linkedMapOf(
            "encryption" to "none", "security" to "reality", "type" to transport.wireName,
            "pbk" to publicKey.trim(), "sid" to shortId.trim(), "sni" to serverName.trim(),
            "fp" to fingerprint.trim().ifEmpty { "chrome" }, "spx" to spiderX.trim()
        )
        if (transport != ManualTransport.GRPC && flow.isNotBlank()) fields["flow"] = flow.trim()
        when (transport) {
            ManualTransport.TCP -> Unit
            ManualTransport.XHTTP -> {
                fields["path"] = path
                fields["host"] = host.trim()
                fields["mode"] = mode.trim().ifEmpty { "auto" }
                if (padding.isNotBlank()) fields["x_padding_bytes"] = padding.trim()
            }
            ManualTransport.GRPC -> {
                fields["serviceName"] = serviceName
                fields["authority"] = authority.trim()
                fields["mode"] = if (multiMode) "multi" else "gun"
            }
        }
        val query = fields.entries.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
        return "vless://${encode(uuid.trim())}@$hostPart:${port.trim()}?$query"
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
