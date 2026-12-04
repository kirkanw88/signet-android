package com.signet.client

import org.junit.Assert.*
import org.junit.Test

class VpnPermissionGateTest {
    @Test fun backgroundPingWithoutConsentSkipsAndDoesNotReserveDialog() {
        val gate = VpnPermissionGate()
        val ping = VpnRequest(VpnAction.PING_ALL)
        assertEquals(VpnPermissionDecision.SKIP, gate.offer(ping, needsPermission = true, automatic = true))
        assertNull(gate.pending)
        assertEquals(VpnPermissionDecision.RUN, gate.offer(ping, needsPermission = false, automatic = true))
    }

    @Test fun grantResumesFirstManualActionExactlyOnceEvenAfterRecreation() {
        val first = VpnRequest(VpnAction.PING_SERVER, "server")
        val gate = VpnPermissionGate()
        assertEquals(VpnPermissionDecision.REQUEST, gate.offer(first, needsPermission = true))
        assertEquals(VpnPermissionDecision.SKIP, gate.offer(VpnRequest(VpnAction.CONNECT), needsPermission = true))
        assertEquals(VpnPermissionDecision.SKIP, gate.offer(VpnRequest(VpnAction.PING_ALL), needsPermission = true))

        val restored = VpnPermissionGate().apply { restore(checkNotNull(gate.pending)) }
        val resumed = mutableListOf<VpnRequest>()
        repeat(2) { restored.complete(true, { resumed += it }, { fail("Unexpected denial") }) }
        assertEquals(listOf(first), resumed)
        assertNull(restored.pending)
    }

    @Test fun denialDoesNotRunPingAndManualRetryCanRequestConsent() {
        val gate = VpnPermissionGate()
        val ping = VpnRequest(VpnAction.PING_SUBSCRIPTION, "subscription")
        assertEquals(VpnPermissionDecision.REQUEST, gate.offer(ping, needsPermission = true))
        gate.complete(false, { fail("Denied Ping cannot run") }, { assertEquals(ping, it) })
        assertNull(gate.pending)
        assertEquals(VpnPermissionDecision.REQUEST, gate.offer(ping, needsPermission = true))
    }
}
