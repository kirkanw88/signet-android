package com.signet.core

import org.junit.Test
import kotlin.test.assertEquals

class NativeFailureTest {
    @Test fun distinguishesNativeCausesFromTheConfigWrapper() {
        val cases=listOf(
            "xray is already running" to "CORE_ALREADY_RUNNING",
            "invalid config: unknown protocol" to "INVALID_CONFIG",
            "failed to create tun > bad file descriptor" to "TUN_FD_ERROR",
            "listen tcp 127.0.0.1:23456: bind: address already in use" to "METRICS_PORT_CONFLICT",
            "listen tcp 127.0.0.1:23457: bind: address already in use" to "ADDRESS_IN_USE",
            "failed to build routing > failed to load geosite.dat" to "GEO_ASSET_ERROR",
            "failed to dial private.example > tls: x509: unknown authority" to "TLS_CERTIFICATE_ERROR",
            "remote error: tls: handshake failure" to "TLS_HANDSHAKE_ERROR",
            "proxy authentication required" to "PROXY_AUTH_ERROR",
            "unexpected EOF" to "UNEXPECTED_EOF",
            "connection reset by peer" to "CONNECTION_RESET"
        )
        for ((message,code) in cases) assertEquals(code, NativeFailure.classify("runXray",message,23456))
        assertEquals("CORE_STOP_FAILED",NativeFailure.classify("stopXray","unexpected EOF"))
    }
}
