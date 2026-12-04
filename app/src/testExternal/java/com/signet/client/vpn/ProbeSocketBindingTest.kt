package com.signet.client.vpn

import org.junit.Assert.*
import org.junit.Test

class ProbeSocketBindingTest {
    @Test fun physicalSystemDefaultNeedsNeitherVpnProtectionNorExplicitBind() {
        val result = ProbeSocketBinding(
            route = { ProbeRoute("mobile", needsProtection = false, usesSystemDefault = true) },
            protect = { error("No active VPN") },
            bind = { error("System default must not be rebound") },
        ).configure()
        assertEquals(ProbeSocketResult.OK, result)
    }

    @Test fun rebindsToReplacementWhenThePreviousNetworkDisappears() {
        val routes = ArrayDeque(listOf(ProbeRoute("wifi", true), ProbeRoute("mobile", true)))
        val bound = mutableListOf<String>()
        var permissions = 0
        val result = ProbeSocketBinding(
            route = { routes.removeFirst() },
            protect = { permissions++; true },
            bind = { name ->
                bound += name
                if (name == "wifi") ProbeSocketResult.NETWORK_LOST else ProbeSocketResult.OK
            },
        ).configure()
        assertEquals(ProbeSocketResult.OK, result)
        assertEquals(listOf("wifi", "mobile"), bound)
        assertEquals(1, permissions)
    }

    @Test fun failsClosedIfVpnAppearsDuringHandoverAndProtectIsDenied() {
        val routes = ArrayDeque(listOf(ProbeRoute("wifi", false), ProbeRoute("mobile", true)))
        val bound = mutableListOf<String>()
        val result = ProbeSocketBinding(
            route = { routes.removeFirst() },
            protect = { false },
            bind = { bound += it; ProbeSocketResult.NETWORK_LOST },
        ).configure()
        assertEquals(ProbeSocketResult.PROTECT_DENIED, result)
        assertEquals(listOf("wifi"), bound)
    }

    @Test fun noRetryAfterPolicyOrDescriptorFailureAndNoUnboundSuccess() {
        for (error in listOf(ProbeSocketResult.BIND_DENIED, ProbeSocketResult.BIND_FD, ProbeSocketResult.BIND_IO)) {
            var snapshots = 0
            var binds = 0
            val result = ProbeSocketBinding(
                route = { snapshots++; ProbeRoute("wifi", false) },
                protect = { error("No active VPN") },
                bind = { binds++; error },
            ).configure()
            assertEquals(error, result)
            assertEquals(if (error == ProbeSocketResult.BIND_IO) 2 else 1, snapshots)
            assertEquals(1, binds)
        }
    }
}
