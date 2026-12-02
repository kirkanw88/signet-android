package com.signet.client.vpn

import org.junit.Test
import org.junit.Assert.*

class ProbeFreshnessTest {
    @Test fun onlySuccessfulRecentMatchingMeasurementsAreReusable() {
        assertTrue(ProbeFreshness.isFresh(1000, 60999, true, true))
        assertFalse(ProbeFreshness.isFresh(1000, 61000, true, true))
        assertFalse(ProbeFreshness.isFresh(1000, 2000, false, true))
        assertFalse(ProbeFreshness.isFresh(1000, 2000, true, false))
        assertFalse(ProbeFreshness.isFresh(1000, 999, true, true))
        assertFalse(ProbeFreshness.isFresh(0, 1000, true, true))
    }
}
