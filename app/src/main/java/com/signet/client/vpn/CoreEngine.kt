package com.signet.client.vpn

import android.net.Network
import android.net.VpnService
import com.signet.core.Profiles
import com.signet.core.Server
import org.json.JSONObject
import java.io.File

/** Android owns the TUN fd. Every engine must stop before the service closes it. */
internal data class EngineSession(
    val service: VpnService,
    val network: Network,
    val bootstrapDns: String,
    val server: Server,
    val tunFd: Int,
    val assets: File,
    val fallbackDns: String,
    val metricsPort: Int
)

internal data class EngineTraffic(val uploaded: Long, val downloaded: Long)

internal interface CoreEngine {
    val name: String
    val dnsAddress: String
    fun attach(service: VpnService, dns: String, network: Network)
    fun prepare(server: Server, fallbackDns: String, network: Network) = Unit
    fun validatePrepared(assets: File) = Unit
    fun validateBeforeTun(server: Server, assets: File, dns: String, metricsPort: Int) = Unit
    fun freeMetricsPort(): Int
    fun start(session: EngineSession)
    fun running(): Boolean
    /** null means the host reads libXray's loopback metrics endpoint. */
    fun traffic(): EngineTraffic? = null
    fun stop(service: VpnService)
}

internal class LibXrayEngine : CoreEngine {
    override val name = "libXray"
    override val dnsAddress = com.signet.core.AndroidDns.ADDRESS
    override fun attach(service: VpnService, dns: String, network: Network) =
        NativeCore.attach(service, dns, network)
    override fun freeMetricsPort(): Int =
        NativeCore.call("getFreePorts", JSONObject().put("count", 1))
            .getJSONArray("ports").getInt(0)
    override fun validateBeforeTun(server: Server, assets: File, dns: String, metricsPort: Int) {
        NativeCore.requireStopped()
        val config = Profiles.androidRuntime(server, 0, metricsPort, assets.absolutePath, dns)
        // testXray constructs inbounds. A dummy fd must never reach the TUN constructor.
        // The real TUN inbound and fd are checked by runXray after establish().
        config.remove("inbounds")
        config.getJSONObject("env").remove("xray.tun.fd")
        NativeCore.call("testXray", JSONObject().put("xrayJson", config.toString()), metricsPort)
    }
    override fun start(session: EngineSession) {
        val config = Profiles.androidRuntime(session.server, session.tunFd, session.metricsPort,
            session.assets.absolutePath, session.fallbackDns)
        NativeCore.requireStopped()
        NativeCore.call("runXray", JSONObject().put("xrayJson", config.toString()), session.metricsPort)
    }
    override fun running(): Boolean = NativeCore.running()
    override fun stop(service: VpnService) {
        try { NativeCore.stopAndVerify() } finally { NativeCore.detach(service) }
    }
}
