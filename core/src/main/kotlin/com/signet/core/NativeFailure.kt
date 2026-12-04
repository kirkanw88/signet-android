package com.signet.core

/** Match native causes before generic wrappers such as "failed to build config". */
object NativeFailure {
    fun geoDetail(message: String): String {
        val text = message.take(8192).lowercase(java.util.Locale.ROOT)
        return when {
            "permission denied" in text -> "ASSET_ACCESS"
            "failed to open" in text || "no such file" in text || "cannot find the file" in text -> "ASSET_FILE"
            "unmarshal" in text || "unexpected eof" in text -> "ASSET_FORMAT"
            "failed to check code" in text || "code not found" in text ||
                ("failed to load code" in text && text.trimEnd().endsWith("> eof")) -> "ASSET_CATEGORY"
            else -> "ASSET_UNCLASSIFIED"
        }
    }

    fun classify(method: String, message: String, metricsPort: Int? = null): String {
        val text = message.take(8192).lowercase(java.util.Locale.ROOT)
        fun has(vararg patterns: String) = patterns.any(text::contains)
        return when {
            method == "stopXray" -> "CORE_STOP_FAILED"
            has("already running", "requires an isolated process without a managed") -> "CORE_ALREADY_RUNNING"
            has("address already in use", "eaddrinuse") ->
                if (metricsPort != null && has("127.0.0.1:$metricsPort:", "127.0.0.1:$metricsPort ", "metrics"))
                    "METRICS_PORT_CONFLICT" else "ADDRESS_IN_USE"
            has("tun.fd", "tun fd", "bad file descriptor", "tun device", "failed to create tun") -> "TUN_FD_ERROR"
            has("geoip", "geosite", "geoip.dat", "geosite.dat", "failed to load geodata") -> "GEO_ASSET_ERROR"
            has("x509:", "certificate verification", "certificate verify", "certificate signed", "certificate is valid") -> "TLS_CERTIFICATE_ERROR"
            has("tls handshake", "tls:", "reality: processed invalid connection") -> "TLS_HANDSHAKE_ERROR"
            has("proxy authentication required", "proxy authentication failed", "invalid proxy credentials", "status code 407") -> "PROXY_AUTH_ERROR"
            has("unexpected eof") -> "UNEXPECTED_EOF"
            has("connection reset") -> "CONNECTION_RESET"
            has("failed to build", "failed to parse", "invalid config", "unknown config", "unknown protocol") -> "INVALID_CONFIG"
            else -> ProbeErrors.native(message)
        }
    }
}
