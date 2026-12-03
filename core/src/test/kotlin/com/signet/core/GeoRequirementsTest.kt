package com.signet.core

import org.junit.Test
import kotlin.test.*

class GeoRequirementsTest {
    @Test fun validatesAllUsedRoutingAndDnsCategoriesWithoutChangingProfiles() {
        val raw="""{"routing":{"rules":[{"domain":["geosite:ru-blocked","full:example.com"],"ip":["geoip:ru"]}]},"dns":{"servers":[{"domains":["geosite:google"],"expectIPs":["geoip:cn"]}]}}"""
        val required=GeoRequirements.collect(sequenceOf(raw,raw))
        assertEquals(setOf("geosite:private","geosite:ru-blocked","geosite:google"),required.domains)
        assertEquals(setOf("geoip:private","geoip:ru","geoip:cn"),required.ips)
    }
    @Test fun rejectsOversizedValidationRequests() {
        val raw="""{"routing":{"rules":[{"domain":["geosite:${"x".repeat(513)}"]}]}}"""
        assertFailsWith<IllegalArgumentException>{GeoRequirements.collect(sequenceOf(raw))}
    }
}
