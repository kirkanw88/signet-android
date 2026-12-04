package com.signet.client

internal enum class VpnAction { CONNECT, PING_ALL, PING_SUBSCRIPTION, PING_SERVER }
internal data class VpnRequest(val action: VpnAction, val target: String? = null)
internal enum class VpnPermissionDecision { RUN, REQUEST, SKIP }

internal class VpnPermissionGate {
    var pending: VpnRequest? = null
        private set

    fun offer(request: VpnRequest, needsPermission: Boolean, automatic: Boolean = false): VpnPermissionDecision {
        if (pending != null) return VpnPermissionDecision.SKIP
        if (!needsPermission) return VpnPermissionDecision.RUN
        if (automatic) return VpnPermissionDecision.SKIP
        pending = request
        return VpnPermissionDecision.REQUEST
    }

    fun restore(request: VpnRequest) { pending = request }

    fun complete(granted: Boolean, run: (VpnRequest) -> Unit, denied: (VpnRequest) -> Unit) {
        val request = pending ?: return
        pending = null
        if (granted) run(request) else denied(request)
    }
}
