package com.signet.client.vpn

import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

class ProbeDiagnosticsTest {
    @Test fun distinguishesCarrierFailureFromTargetTrustFailure() {
        val raw = "failed to process outbound traffic > failed to dial > tls: x509: wrong hostname private.example"
        val native = ProbeFailure.nativeTls(raw)
        assertEquals("CARRIER_TLS", native)
        val closed = SSLHandshakeException("connection closed")
        assertEquals("CARRIER_TLS", ProbeFailure.request(closed, true, false, native))
        assertEquals("TLS_UNCONFIRMED", ProbeFailure.request(closed, true, false, null))
        assertEquals("TARGET_CERTIFICATE", ProbeFailure.request(
            SSLHandshakeException("verification").apply { initCause(CertificateException("untrusted")) },
            true, false, null
        ))
        assertEquals("IO", ProbeFailure.request(EOFException(), true, true, native))
    }

    @Test fun genericEofAndUnrelatedCertificateTextAreNotCarrierTls() {
        assertNull(ProbeFailure.nativeTls("failed to process outbound traffic > EOF"))
        assertNull(ProbeFailure.nativeTls("request contains tls: or x509:"))
        assertEquals("CARRIER_REALITY", ProbeFailure.nativeTls("REALITY: processed invalid connection"))
    }
}
