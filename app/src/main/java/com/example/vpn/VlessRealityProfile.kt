package com.example.vpn

enum class OutboundProtocol { VLESS, VMESS }

enum class StreamSecurity { REALITY, TLS }

data class VlessRealityProfile(
    val uuid: String,
    val address: String,
    val port: Int,
    val fingerprint: String,
    val flow: String = "",
    val publicKey: String,
    val shortId: String,
    val serverName: String,
    val spiderX: String,

    // Transport settings. Existing profiles remain TCP by default.
    val transport: String = "tcp",

    // XHTTP settings.
    val xhttpMode: String = "auto",
    val xhttpPath: String = "",
    val xhttpHost: String = "",
    val xPaddingBytes: String = "",

    // gRPC transport settings.
    val grpcServiceName: String = "",
    val grpcAuthority: String = "",
    val grpcMultiMode: Boolean = false,
    val label: String = "",
    val protocol: OutboundProtocol = OutboundProtocol.VLESS,
    val security: StreamSecurity = StreamSecurity.REALITY,
    val wsPath: String = "",
    val wsHost: String = "",
    val tlsAlpn: String = "",
    val vmessCipher: String = "auto",
    val xhttpTuning: String = "",
    // Optional origin-to-client VLESS Encryption, including across a TLS-terminating CDN.
    val vlessEncryption: String = "none",
    val policyConflict: Boolean = false,
    // Derived only from a device-bound subscription. Not part of transport identity.
    val managedRegion: String? = null
) {
    override fun toString() = "VlessRealityProfile(transport=$transport)"
}
