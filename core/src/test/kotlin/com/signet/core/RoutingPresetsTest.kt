package com.signet.core

import org.json.JSONObject
import org.junit.Test
import kotlin.test.*

class RoutingPresetsTest {
    private fun profile()=Profiles.parseJson("""{"remarks":"Auto","outbounds":[{"tag":"proxy-a","protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]}},{"tag":"vk-reserve","protocol":"freedom"}],"observatory":{"subjectSelector":["proxy-"],"probeInterval":"10s"},"routing":{"balancers":[{"tag":"auto","selector":["proxy-"],"fallbackTag":"vk-reserve","strategy":{"type":"leastPing"}}],"rules":[{"type":"field","domain":["full:reserve.example"],"outboundTag":"vk-reserve"},{"type":"field","network":"tcp,udp","balancerTag":"auto"}]}}""").single()
    @Test fun subscriptionIsAnExactNoOp() {
        val original=profile()
        assertSame(original,RoutingPresets.apply(original,"subscription"))
    }
    @Test fun presetsPreserveOriginalPolicyAndObservatoryAndExplicitReserve() {
        val original=profile();val before=JSONObject(original.config)
        for(preset in RoutingPresets.choices.keys.filter { it!="subscription" }) {
            val after=JSONObject(RoutingPresets.apply(original,preset).config)
            assertEquals(before.getJSONArray("outbounds").toString(),after.getJSONArray("outbounds").toString())
            assertEquals(before.getJSONObject("observatory").toString(),after.getJSONObject("observatory").toString())
            assertEquals(before.getJSONObject("routing").getJSONArray("balancers").toString(),after.getJSONObject("routing").getJSONArray("balancers").toString())
            assertEquals(before.getJSONObject("routing").getJSONArray("rules").getJSONObject(0).toString(),after.getJSONObject("routing").getJSONArray("rules").getJSONObject(0).toString())
        }
        assertEquals(before.toString(),JSONObject(original.config).toString())
    }
    @Test fun neededUsesAvailableDomainDatasetWithoutInvalidGeoipCountry() {
        val config=RoutingPresets.apply(profile(),"needed").config
        assertTrue(config.contains("geosite:ru-blocked"))
        assertFalse(config.contains("geoip:ru-blocked"))
    }
}
