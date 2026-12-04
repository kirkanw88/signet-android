package com.signet.client.vpn

/** Result of configuring one outbound socket, without addresses or exception messages. */
internal enum class ProbeSocketResult {
    OK, PROTECT_DENIED, NETWORK_LOST, BIND_DENIED, BIND_FD, BIND_IO
}

internal data class ProbeRoute<N>(
    val physical: N?,
    val needsProtection: Boolean,
    val usesSystemDefault: Boolean = false,
)

internal class ProbeSocketBinding<N>(
    private val route: () -> ProbeRoute<N>,
    private val protect: () -> Boolean,
    private val bind: (N) -> ProbeSocketResult,
) {
    fun configure(): ProbeSocketResult {
        val first = route()
        val selected = first.physical ?: return ProbeSocketResult.NETWORK_LOST
        // With a physical default Android already routes this socket to the
        // chosen network. An explicit netd bind adds a failure point here.
        if (first.usesSystemDefault && !first.needsProtection) return ProbeSocketResult.OK
        if (first.needsProtection && !protect()) return ProbeSocketResult.PROTECT_DENIED

        val result = bind(selected)
        if (result == ProbeSocketResult.OK || result == ProbeSocketResult.BIND_DENIED ||
            result == ProbeSocketResult.BIND_FD) return result

        // The socket has not connected yet. Refresh once after a failed bind
        // instead of repeatedly using a network that no longer exists.
        val fresh = route()
        val replacement = fresh.physical ?: return ProbeSocketResult.NETWORK_LOST
        if (fresh.needsProtection && !first.needsProtection && !protect()) {
            return ProbeSocketResult.PROTECT_DENIED
        }
        if (fresh.usesSystemDefault && !fresh.needsProtection && !first.needsProtection) {
            return ProbeSocketResult.OK
        }
        return if (replacement != selected) bind(replacement) else result
    }
}
