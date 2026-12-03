package com.signet.client.vpn

import org.junit.Test
import org.junit.Assert.*

class ProbeFreshnessTest {
    @Test fun fingerprintInvalidatesEveryInputWithoutStoringSecrets() {
        val initial = ProbeFreshness.fingerprint("profile-secret", "url/mode/options", "wifi/ip/dns")
        assertEquals(64, initial.length)
        assertEquals(initial, ProbeFreshness.fingerprint("profile-secret", "url/mode/options", "wifi/ip/dns"))
        assertNotEquals(initial, ProbeFreshness.fingerprint("changed", "url/mode/options", "wifi/ip/dns"))
        assertNotEquals(initial, ProbeFreshness.fingerprint("profile-secret", "different-url", "wifi/ip/dns"))
        assertNotEquals(initial, ProbeFreshness.fingerprint("profile-secret", "url/mode/options", "lte/ip/dns"))
        assertNotEquals(ProbeFreshness.fingerprint("ab", "c", "d"), ProbeFreshness.fingerprint("a", "bc", "d"))
        assertFalse(initial.contains("secret"))
    }
    @Test fun onlySuccessfulRecentMatchingMeasurementsAreReusable() {
        assertTrue(ProbeFreshness.isFresh(1000, 60999, true, true))
        assertFalse(ProbeFreshness.isFresh(1000, 61000, true, true))
        assertFalse(ProbeFreshness.isFresh(1000, 2000, false, true))
        assertFalse(ProbeFreshness.isFresh(1000, 2000, true, false))
        assertFalse(ProbeFreshness.isFresh(1000, 999, true, true))
        assertFalse(ProbeFreshness.isFresh(0, 1000, true, true))
    }
}
