package com.signet.client

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signet.client.data.Repository
import com.signet.client.vpn.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import java.net.*
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.*
import java.io.File

/** Generated public loopback fixtures only; private CA/server keys never enter the APK. */
@RunWith(AndroidJUnit4::class)
class TemplateTransportTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    @Test fun xdriveTemplate()=verify("xdrive")
    @Test fun masqueHttp2ConnectIp()=verify("masque-h2")
    @Test fun masqueHttp3ConnectIp()=verify("masque-h3")
    @Test fun remnawaveAutoBalancer()=verify("remnawave-auto")
    @Test fun remnawaveSplitRules()=verify("remnawave-split")
    @Test fun remnawaveDefaultRenderedTemplate()=verify("remnawave-default")
    @Test fun remnawaveUsesVkReserveWhenPrimaryCannotAuthenticate()=verify("remnawave-fallback")
    @Test fun rawTls()=verify("raw-tls")
    @Test fun tlsVision()=verify("tls-vision")
    @Test fun realityWithEmptyShortId()=verify("reality-empty-sid")
    @Test fun xhttpAuto()=verify("xhttp-auto")
    @Test fun xhttpTls()=verify("xhttp-tls")
    @Test fun xhttpStreamUp()=verify("xhttp-stream-up")
    @Test fun xhttpStreamOne()=verify("xhttp-stream-one")
    @Test fun hysteria2()=verify("hysteria2")

    @Test fun pingSeparatesCarrierTlsFromTargetCertificateAcrossWorkers()=runBlocking<Unit> {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localVpn")=="true")
        val options=com.signet.core.ProbeSettings(mode=com.signet.core.ProbeMode.OUTBOUND,
            url="https://198.18.0.2:18443/",timeoutMs=12000)
        val fixtures=JSONObject(instrumentation.context.assets.open("local-profiles.json").bufferedReader().use{it.readText()})
        val raw=fixtures.getJSONObject("profiles").getJSONObject("raw-tls")
        val tls=raw.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("tlsSettings")
        val valid=com.signet.core.Profiles.parseJson(raw.toString()).single()
        tls.put("serverName","incorrect.signet.test")
        val invalid=com.signet.core.Profiles.parseJson(raw.toString()).single()
        suspend fun measure(profile:com.signet.core.Server,worker:Int):ProbeMeasurement =
            Probes.measureDetailed(context,listOf(profile),options,worker=worker).getValue(profile.id)
        val single=measure(valid,0)
        assertEquals("Trusted carrier must reach the independently untrusted target", "TARGET_CERTIFICATE",single.status)
        assertNull(single.delay)
        for(parallelism in listOf(2,4,8)) coroutineScope {
            (1..parallelism).map { worker -> async {
                val badCarrier = worker == 2
                val result = measure(if(badCarrier)invalid else valid,worker)
                assertEquals("worker=$worker concurrency=$parallelism",
                    if(badCarrier)"CARRIER_TLS" else "TARGET_CERTIFICATE",result.status)
                assertNull(result.delay)
            } }.awaitAll()
        }
    }

    private fun verify(name:String)=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localVpn")=="true")
        assertNull("VPN consent must be granted by the emulator fixture",VpnService.prepare(context))
        val fixtures=JSONObject(instrumentation.context.assets.open("local-profiles.json").bufferedReader().use{it.readText()})
        val config=fixtures.getJSONObject("profiles").getJSONObject(name)
        if(name in setOf("masque-h3","hysteria2"))config.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings").put("address","10.0.2.2")
        val repository=get<Repository>(Repository::class.java);repository.awaitReady()
        val previousSettings=repository.state.value.settings
        // geosite:google intentionally blocks gstatic; choose an allowed HTTPS health target.
        repository.settings(previousSettings.copy(connectionCheckUrl="https://example.com",probes=previousSettings.probes.copy(mode=com.signet.core.ProbeMode.TCP,url="https://www.gstatic.com/generate_204")))
        repository.import(config.toString())
        val sub=repository.state.value.subscriptions.last()
        val server=sub.servers.single();repository.select(server.id)
        val original=server.config
        try {
            assertTrue("Native validation $name",Probes.validate(context,server));delay(700)
            context.startForegroundService(Intent(context,SignetVpnService::class.java))
            val status=withTimeout(55_000){VpnState.status.first{it.phase==VpnPhase.CONNECTED||it.phase==VpnPhase.ERROR}}
            assertEquals("$name: ${status.error}",VpnPhase.CONNECTED,status.phase)
            assertTrue(http("allowed.signet.test").contains("signet-local-lab"))
            if(name=="remnawave-auto") {
                // Exercise command cancellation while an earlier native session is being replaced.
                val before=VpnState.status.value.since
                repeat(3) {
                    context.startForegroundService(Intent(context,SignetVpnService::class.java).setAction("SWITCH_SERVER"))
                    delay(80)
                }
                val reconnected=withTimeout(70_000) { VpnState.status.first {
                    (it.phase==VpnPhase.CONNECTED&&it.since>before)||it.phase==VpnPhase.ERROR
                } }
                assertEquals("Repeated reconnect failed",VpnPhase.CONNECTED,reconnected.phase)
                assertTrue("Traffic after repeated reconnect",http("allowed.signet.test").contains("signet-local-lab"))
                val beforeStopStart=VpnState.status.value.since
                context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
                context.startForegroundService(Intent(context,SignetVpnService::class.java))
                val restarted=withTimeout(70_000){VpnState.status.first{
                    (it.phase==VpnPhase.CONNECTED&&it.since>beforeStopStart)||it.phase==VpnPhase.ERROR
                }}
                assertEquals("Rapid STOP/START failed",VpnPhase.CONNECTED,restarted.phase)
                delay(3500)
                assertTrue("Stale STOP closed the new session",NativeCore.call("getXrayState").optBoolean("running"))
                assertTrue("Traffic after rapid STOP/START",http("allowed.signet.test").contains("signet-local-lab"))
                fun shell(command:String)=ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
                try {
                    shell("input keyevent 223");delay(1200)
                    shell("input keyevent 224");shell("wm dismiss-keyguard");delay(1800)
                    assertTrue("Traffic after screen-off/unlock",http("allowed.signet.test").contains("signet-local-lab"))
                    assertEquals("Auto policy changed during recovery",original,repository.state.value.server!!.config)
                } finally {shell("input keyevent 224");shell("wm dismiss-keyguard")}
                val connectedAt=VpnState.status.value.since
                try {
                    shell("svc wifi disable");shell("svc data disable")
                    val waiting=withTimeout(20_000){VpnState.status.first{it.phase==VpnPhase.RECONNECTING}}
                    assertTrue("Network loss dropped the leak-guard TUN",waiting.tunActive)
                    val manager=context.getSystemService(android.net.ConnectivityManager::class.java)
                    assertTrue("Android no longer owns the VPN network",manager.allNetworks.any {
                        manager.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
                    })
                } finally {shell("svc data enable");shell("svc wifi enable")}
                val restored=withTimeout(70_000){VpnState.status.first{
                    (it.phase==VpnPhase.CONNECTED&&it.since>connectedAt)||it.phase==VpnPhase.ERROR
                }}
                assertEquals("Network restoration failed",VpnPhase.CONNECTED,restored.phase)
                assertTrue("Traffic after network restoration",http("allowed.signet.test").contains("signet-local-lab"))
            }
            // HTTPS through an address reachable only via the fixture's VPN routing.
            val certificates=fixtures.getJSONArray("ca");val pem=(0 until certificates.length()).joinToString("\n"){certificates.getString(it)}
            val ca=CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream())
            val keys=KeyStore.getInstance(KeyStore.getDefaultType()).apply{load(null);setCertificateEntry("lab",ca)}
            val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(keys)}
            val tls=SSLContext.getInstance("TLS").apply{init(null,trust.trustManagers,null)}
            val connection=URL("https://198.18.0.2:18443/").openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            connection.sslSocketFactory=tls.socketFactory;connection.connectTimeout=12_000;connection.readTimeout=12_000
            try{assertEquals(200,connection.responseCode);assertTrue(connection.inputStream.bufferedReader().readText().contains("signet-local-lab"))}finally{connection.disconnect()}
            DatagramSocket().use{socket->
                socket.soTimeout=12_000
                val query=byteArrayOf(0x12,0x34,1,0,0,1,0,0,0,0,0,0,4)+"echo".toByteArray()+byteArrayOf(6)+"signet".toByteArray()+byteArrayOf(4)+"test".toByteArray()+byteArrayOf(0,0,1,0,1)
                socket.send(DatagramPacket(query,query.size,InetAddress.getByName("198.18.0.3"),53))
                val response=DatagramPacket(ByteArray(4096),4096);socket.receive(response)
                assertEquals(0x12,response.data[0].toInt());assertEquals(0x34,response.data[1].toInt())
            }
            if(name in setOf("remnawave-auto","remnawave-split","remnawave-fallback"))assertFalse("Sniffed domain must be blocked",runCatching{http("blocked.signet.test").contains("signet-local-lab")}.getOrDefault(false))
            if(name=="remnawave-split") {
                for(domain in listOf("google.com","www.gstatic.com"))assertFalse("geosite:google must block $domain",runCatching{http(domain).contains("signet-local-lab")}.getOrDefault(false))
                assertTrue("GeoIP private must use the physical direct outbound",http("direct.signet.test","10.0.2.2").contains("signet-local-lab"))
            }
            assertTrue("Validation while TUN is active",Probes.validate(context,server));delay(700)
            assertEquals("Probes must preserve the policy",original,repository.state.value.server!!.config)
            assertTrue("TUN still works after isolated probe",http("allowed.signet.test").contains("signet-local-lab"))
            val memoryDirectory=File(context.getExternalFilesDir(null),"vpn-memory").apply{mkdirs()}
            val memory=ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("dumpsys meminfo ${context.packageName}")).bufferedReader().use{it.readText()}
            assertTrue("Active debug-process memory snapshot",memory.contains("TOTAL PSS"))
            File(memoryDirectory,"$name.txt").writeText("Debug instrumentation process, VPN active, UI closed. Not release/soak proof.\n"+memory)
        } finally {
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            repository.remove(sub.id)
            repository.settings(previousSettings)
        }
    }
    private fun http(host:String,address:String="198.18.0.1"):String=Socket().use{socket->
        socket.connect(InetSocketAddress(address,18480),12_000);socket.soTimeout=5_000
        socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
        socket.getInputStream().bufferedReader().readText().take(65536)
    }
}
