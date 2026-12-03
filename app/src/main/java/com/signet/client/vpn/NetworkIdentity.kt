package com.signet.client.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** Includes link changes on the same Network: DHCP, DNS and IP renewals. Never logged. */
internal object NetworkIdentity {
    fun link(manager: ConnectivityManager, network: Network): String {
        val properties = manager.getLinkProperties(network)
        return listOf(network.toString(), properties?.interfaceName.orEmpty(),
            properties?.linkAddresses?.map { it.toString() }?.sorted().toString(),
            properties?.dnsServers?.map { it.hostAddress }?.sortedBy { it }.toString(),
            properties?.routes?.map { it.toString() }?.sorted().toString()).joinToString("|")
    }

    fun current(context: Context): String = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val physical = manager.allNetworks.filter {
            manager.getNetworkCapabilities(it)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }.map { link(manager, it) }.sorted()
        val vpn = VpnState.status.value
        physical.joinToString(";") + "|" + listOf(vpn.phase, vpn.serverId, vpn.since, vpn.proxyOnly)
    }.getOrDefault("unavailable")
}
