package com.signet.client

import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signet.client.data.Repository
import com.signet.client.vpn.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import okhttp3.*
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ClientIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun nativeCoreSupportsRequiredShareFormats() {
        assertTrue(NativeCore.version().contains("26.11.9"))
        listOf(
            "vless://00000000-0000-4000-8000-000000000001@example.com:443?security=reality&type=tcp&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&fp=chrome&sni=example.com&sid=0123456789abcdef#Reality",
            "vless://00000000-0000-4000-8000-000000000001@example.com:443?security=tls&type=xhttp&path=%2Fsignet&mode=packet-up&sni=example.com#XHTTP",
            "hysteria2://password@example.com:443?sni=example.com#HY2"
        ).forEach { link ->
            val result=NativeCore.call("convertShareLinksToXrayJson",JSONObject().put("text",link))
            assertTrue(result.getJSONArray("outbounds").length()>0)
        }
    }
    @Test fun encryptedStorageDoesNotContainSubscriptionSecrets()=runBlocking {
        val repository=get<Repository>(Repository::class.java);repository.awaitReady()
        val secret="signet-secret-storage-test"
        val config=JSONObject().put("remarks","storage-test").put("outbounds",JSONArray().put(JSONObject().put("protocol","socks").put("tag","proxy").put("settings",JSONObject().put("servers",JSONArray().put(JSONObject().put("address","127.0.0.1").put("port",10888).put("users",JSONArray().put(JSONObject().put("user",secret).put("pass",secret))))))))
        repository.import(config.toString())
        val sub=repository.state.value.subscriptions.first{it.title=="storage-test"}
        try {
            context.getDatabasePath("signet.db").parentFile!!.listFiles()!!.filter{it.name.startsWith("signet.db")}.forEach {
                assertFalse("Plaintext secret in ${it.name}",String(it.readBytes(),Charsets.ISO_8859_1).contains(secret))
            }
        } finally {repository.remove(sub.id)}
    }
    @Test fun realTunTrafficThroughLocalVlessServer()=runBlocking {
        verifyLocalTun(null)
    }
    @Test fun realTunTrafficThroughLocalRealityVision()=runBlocking {
        verifyLocalTun("vless://00000000-0000-4000-8000-000000000001@10.0.2.2:10889?security=reality&type=tcp&flow=xtls-rprx-vision&pbk=6fJ8ZrtKPl03dmX4FA6WG61MIGgCm_sJKfZ0G4onWw0&fp=chrome&sni=www.microsoft.com&sid=0123456789abcdef#LOCAL%20TEST%20ONLY")
    }
    @Test fun realTunTrafficThroughLocalXhttpReality()=runBlocking {
        verifyLocalTun("vless://00000000-0000-4000-8000-000000000001@10.0.2.2:10890?security=reality&type=xhttp&path=%2Fsignet-local&mode=packet-up&pbk=6fJ8ZrtKPl03dmX4FA6WG61MIGgCm_sJKfZ0G4onWw0&fp=chrome&sni=www.microsoft.com&sid=0123456789abcdef#LOCAL%20TEST%20ONLY")
    }

    @Test fun thirtyRestartsAndThirtyServerSwitchesReleaseTheNativeSession()=runBlocking<Unit> {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localVpn")=="true")
        val repository=get<Repository>(Repository::class.java)
        val before=repository.awaitReady()
        val token=java.util.UUID.randomUUID().toString()
        val profiles=JSONArray()
        for(index in 0..1) profiles.put(JSONObject(
            """{"remarks":"LIFECYCLE-$token-$index","outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":10888,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]}}]}"""
        ))
        repository.import(profiles.toString())
        val sub=repository.state.value.subscriptions.last()
        val intent=Intent(context,SignetVpnService::class.java)
        suspend fun start(serverId:String,action:String?=null) {
            val previous=VpnState.status.value.since
            repository.select(serverId)
            context.startForegroundService(Intent(intent).setAction(action))
            val state=withTimeout(35_000) { VpnState.status.first {
                it.phase==VpnPhase.ERROR || (it.phase==VpnPhase.CONNECTED&&it.since>previous&&it.serverId==serverId)
            } }
            assertEquals(state.error,VpnPhase.CONNECTED,state.phase)
            assertTrue(state.tunActive)
            assertTrue(NativeCore.running())
        }
        suspend fun stop() {
            context.startService(Intent(intent).setAction("STOP"))
            val state=withTimeout(15_000){VpnState.status.first{it.phase in setOf(VpnPhase.DISCONNECTED,VpnPhase.ERROR)}}
            assertEquals(state.error,VpnPhase.DISCONNECTED,state.phase)
            assertFalse(state.tunActive)
            assertFalse("Core must be stopped before another start",NativeCore.running())
        }
        try {
            repository.settings(before.settings.copy(proxyOnly=false,connectOnBoot=false,reconnect=false,connectionCheckUrl="https://example.com"))
            repeat(30) {
                start(sub.servers[it%2].id)
                stop()
            }
            start(sub.servers[0].id)
            repeat(30) { start(sub.servers[(it+1)%2].id,"SWITCH_SERVER") }
            stop()
            assertEquals(profiles.length(),repository.state.value.subscriptions.single{it.id==sub.id}.servers.size)
        } finally {
            context.startService(Intent(intent).setAction("STOP"))
            withTimeout(15_000){VpnState.status.first{it.phase in setOf(VpnPhase.DISCONNECTED,VpnPhase.ERROR)}}
            repository.remove(sub.id)
            repository.settings(before.settings)
            before.selected?.let{repository.select(it)}
        }
    }
    @Test fun localProxyCarriesAuthenticatedHttpsWithoutTun()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("localVpn")=="true")
        assertNull("Grant VPN consent before the test",VpnService.prepare(context))
        val repository=get<Repository>(Repository::class.java)
        val before=repository.awaitReady()
        assertEquals(VpnPhase.DISCONNECTED,VpnState.status.value.phase)
        val name="PROXY-FIXTURE-"+java.util.UUID.randomUUID()
        val config="""{"remarks":"$name","outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":10888,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]},"streamSettings":{"network":"tcp","security":"none"}}]}"""
        val port=java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1")).use{it.localPort}
        repository.import(config)
        val sub=repository.state.value.subscriptions.single{it.title==name}
        try {
            repository.select(sub.servers.single().id)
            repository.settings(before.settings.copy(proxyOnly=true,proxyPort=port,connectOnBoot=false,reconnect=false,connectionCheckUrl="https://example.com"))
            context.startForegroundService(Intent(context,SignetVpnService::class.java).setAction("START_PROXY"))
            val connected=withTimeout(40_000){VpnState.status.first{it.phase==VpnPhase.CONNECTED||it.phase==VpnPhase.ERROR}}
            assertEquals(connected.error,VpnPhase.CONNECTED,connected.phase)
            assertTrue(connected.proxyOnly)
            assertFalse(connected.tunActive)
            val access=requireNotNull(VpnState.proxyAccess.value)
            assertEquals(port,access.port)
            // Password rejection must happen before any destination can be contacted.
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1",port),5000);socket.soTimeout=5000
                val input=java.io.DataInputStream(socket.getInputStream());val output=socket.getOutputStream()
                output.write(byteArrayOf(5,1,2));output.flush()
                assertEquals(5,input.readUnsignedByte());assertEquals(2,input.readUnsignedByte())
                val user=access.username.toByteArray();val wrong="incorrect".toByteArray()
                output.write(byteArrayOf(1,user.size.toByte()));output.write(user);output.write(wrong.size);output.write(wrong);output.flush()
                val accepted=runCatching {input.readUnsignedByte()==1&&input.readUnsignedByte()==0}.getOrDefault(false)
                assertFalse("Incorrect SOCKS password accepted",accepted)
            }
            // UDP ASSOCIATE must use the authenticated control connection and carry actual DNS.
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1",port),5000);socket.soTimeout=10000
                val input=java.io.DataInputStream(socket.getInputStream());val output=socket.getOutputStream()
                output.write(byteArrayOf(5,1,2));output.flush()
                assertEquals(5,input.readUnsignedByte());assertEquals(2,input.readUnsignedByte())
                val user=access.username.toByteArray();val password=access.password.toByteArray()
                output.write(byteArrayOf(1,user.size.toByte()));output.write(user);output.write(password.size);output.write(password);output.flush()
                assertEquals(1,input.readUnsignedByte());assertEquals(0,input.readUnsignedByte())
                output.write(byteArrayOf(5,3,0,1,0,0,0,0,0,0));output.flush()
                assertEquals(5,input.readUnsignedByte());assertEquals(0,input.readUnsignedByte());assertEquals(0,input.readUnsignedByte())
                val length=when(input.readUnsignedByte()){1->4;4->16;else->error("SOCKS UDP address")}
                val address=ByteArray(length).also(input::readFully);val udpPort=input.readUnsignedShort()
                val relay=java.net.InetAddress.getByAddress(address).let {if(it.isAnyLocalAddress)java.net.InetAddress.getByName("127.0.0.1")else it}
                assertTrue("UDP relay escaped loopback",relay.isLoopbackAddress)
                val query=byteArrayOf(0x12,0x34,1,0,0,1,0,0,0,0,0,0,4)+"echo".toByteArray()+byteArrayOf(6)+"signet".toByteArray()+byteArrayOf(4)+"test".toByteArray()+byteArrayOf(0,0,1,0,1)
                val packet=byteArrayOf(0,0,0,1)+java.net.InetAddress.getByName("198.18.0.3").address+byteArrayOf(0,53)+query
                java.net.DatagramSocket().use { udp ->
                    udp.soTimeout=10000
                    udp.send(java.net.DatagramPacket(packet,packet.size,relay,udpPort))
                    val reply=java.net.DatagramPacket(ByteArray(4096),4096);udp.receive(reply)
                    assertTrue("SOCKS UDP did not carry fixture DNS",reply.length>=4&&reply.data.copyOfRange(reply.length-4,reply.length).contentEquals(java.net.InetAddress.getByName("198.18.0.1").address))
                }
            }
            // Exercise SOCKS5 username/password negotiation and domain-name CONNECT.
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1",port),5000)
                socket.soTimeout=10000
                val input=java.io.DataInputStream(socket.getInputStream())
                val output=socket.getOutputStream()
                output.write(byteArrayOf(5,1,2));output.flush()
                assertEquals(5,input.readUnsignedByte())
                assertEquals(2,input.readUnsignedByte())
                val user=access.username.toByteArray(Charsets.UTF_8)
                val pass=access.password.toByteArray(Charsets.UTF_8)
                output.write(byteArrayOf(1,user.size.toByte()));output.write(user)
                output.write(pass.size);output.write(pass);output.flush()
                assertEquals(1,input.readUnsignedByte())
                assertEquals(0,input.readUnsignedByte())
                val host="example.com".toByteArray(Charsets.US_ASCII)
                output.write(byteArrayOf(5,1,0,3,host.size.toByte()));output.write(host)
                output.write(byteArrayOf(1,187.toByte()));output.flush()
                assertEquals(5,input.readUnsignedByte())
                assertEquals(0,input.readUnsignedByte())
                assertEquals(0,input.readUnsignedByte())
                val addressLength=when(input.readUnsignedByte()){1->4;3->input.readUnsignedByte();4->16;else->error("Invalid SOCKS address")}
                input.readFully(ByteArray(addressLength+2))
                val factory=javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
                (factory.createSocket(socket,"example.com",443,true) as javax.net.ssl.SSLSocket).use { tls ->
                    tls.sslParameters=tls.sslParameters.apply{endpointIdentificationAlgorithm="HTTPS"}
                    tls.startHandshake()
                    tls.outputStream.write("GET / HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    tls.outputStream.flush()
                    val status=tls.inputStream.bufferedReader().readLine()
                    assertTrue("SOCKS5 must carry authenticated HTTPS",status?.startsWith("HTTP/1.1 200")==true)
                }
            }
            val proxy=java.net.Proxy(java.net.Proxy.Type.HTTP,java.net.InetSocketAddress("127.0.0.1",port))
            val denied=OkHttpClient.Builder().proxy(proxy).callTimeout(10,TimeUnit.SECONDS).build()
            try {
                assertTrue("Unauthenticated HTTPS proxy request must be rejected",runCatching{
                    denied.newCall(Request.Builder().url("https://example.com").build()).execute().use{it.isSuccessful}
                }.getOrDefault(false).not())
            } finally {denied.connectionPool.evictAll();denied.dispatcher.executorService.shutdown()}
            val client=OkHttpClient.Builder().proxy(proxy).proxyAuthenticator{_,response->
                if(response.request.header("Proxy-Authorization")!=null)null
                else response.request.newBuilder().header("Proxy-Authorization",Credentials.basic(access.username,access.password)).build()
            }.callTimeout(20,TimeUnit.SECONDS).build()
            try {
                client.newCall(Request.Builder().url("https://example.com").build()).execute().use{
                    assertEquals(200,it.code)
                    assertTrue(it.body!!.string().contains("Example Domain"))
                }
            }finally{client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            java.net.ServerSocket().use { busy ->
                busy.reuseAddress=true;busy.bind(java.net.InetSocketAddress("127.0.0.1",port))
                context.startForegroundService(Intent(context,SignetVpnService::class.java).setAction("START_PROXY"))
                withTimeout(20_000){VpnState.status.first{it.phase==VpnPhase.ERROR}}
                assertFalse("Busy proxy port created a TUN",VpnState.status.value.tunActive)
                assertNull("Busy port exposed proxy credentials",VpnState.proxyAccess.value)
                assertFalse("Busy port left a native core running",NativeCore.call("getXrayState").optBoolean("running"))
                delay(500)
                assertEquals("Service teardown hid the error",VpnPhase.ERROR,VpnState.status.value.phase)
            }
            // Stale explicit commands must never silently change the selected mode.
            for(proxySetting in listOf(false,true)) {
                context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
                withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
                repository.settings(repository.state.value.settings.copy(proxyOnly=proxySetting))
                context.startForegroundService(Intent(context,SignetVpnService::class.java).apply {
                    if(!proxySetting)action="START_PROXY"
                })
                withTimeout(20_000){VpnState.status.first{it.phase==VpnPhase.ERROR}}
                assertFalse("Mode mismatch created a TUN",VpnState.status.value.tunActive)
                assertNull("Mode mismatch exposed a proxy",VpnState.proxyAccess.value)
                assertFalse("Mode mismatch started the native core",NativeCore.call("getXrayState").optBoolean("running"))
            }
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            context.startForegroundService(Intent(context,SignetVpnService::class.java).setAction("START_PROXY"))
            withTimeout(40_000){VpnState.status.first{it.phase==VpnPhase.CONNECTED}}
            assertTrue("Proxy credentials must rotate after restart",requireNotNull(VpnState.proxyAccess.value).password!=access.password)
        }finally{
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            try {
                withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
                assertNull(VpnState.proxyAccess.value)
            }finally {
                repository.remove(sub.id)
                before.selected?.let{repository.select(it)}
                repository.settings(before.settings)
            }
        }
    }

    private suspend fun verifyLocalTun(link: String?) {
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue("Start the authorized local fixture and pass -e localVpn true",args.getString("localVpn")=="true")
        assertNull("Grant VPN consent with adb appops before this test",VpnService.prepare(context))
        val repository=get<Repository>(Repository::class.java);repository.awaitReady()
        val config="""{"remarks":"LOCAL TEST ONLY","signet":{"countryCode":"DE","city":"Test fixture","latitude":50.1,"longitude":8.6},"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"10.0.2.2","port":10888,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]},"streamSettings":{"network":"tcp","security":"none"}}]}"""
        val imported=if(link==null)config else NativeCore.call("convertShareLinksToXrayJson",JSONObject().put("text",link)).put("remarks","LOCAL TEST ONLY").toString()
        // Only the public local test fixture is written here; never user subscriptions.
        context.cacheDir.resolve("local-fixture-config.json").writeText(imported)
        repository.import(imported.replace("10.0.2.2","127.0.0.1"))
        val sub=repository.state.value.subscriptions.first{it.title=="LOCAL TEST ONLY"}
        repository.select(sub.servers.first().id)
        try {
            val tcpOptions=com.signet.core.ProbeSettings(mode=com.signet.core.ProbeMode.TCP,timeoutMs=12000)
            val beforeTun=Probes.measureDetailed(context,sub.servers,tcpOptions)
            assertNotNull("TCP must carry HTTPS before TUN: ${beforeTun[sub.servers.first().id]?.status}",beforeTun[sub.servers.first().id]?.delay)
            delay(700)
            if(link==null){
                // Same listening fixture and transport, but deliberately invalid VLESS credentials.
                // A raw TCP connect would falsely report success.
                java.net.Socket().use{it.connect(java.net.InetSocketAddress("127.0.0.1",10888),3000)}
                val broken=com.signet.core.Profiles.parseJson(sub.servers.first().config.replace("00000000-0000-4000-8000-000000000001","00000000-0000-4000-8000-000000000099")).single()
                val result=Probes.measureDetailed(context,listOf(broken),tcpOptions)[broken.id]
                assertNotNull("Probe must return a result",result)
                assertNull("Listening port with invalid VPN credentials must not show latency",result?.delay)
                assertNotEquals("OK",result?.status)
                delay(700)
            }
            context.startForegroundService(Intent(context,SignetVpnService::class.java))
            val connected=withTimeout(40_000){VpnState.status.first{it.phase==VpnPhase.CONNECTED||it.phase==VpnPhase.ERROR}}
            assertEquals(connected.error,VpnPhase.CONNECTED,connected.phase)
            val client=OkHttpClient.Builder().callTimeout(20,TimeUnit.SECONDS).build()
            try {
                client.newCall(Request.Builder().url("https://example.com").build()).execute().use{response->assertEquals(200,response.code);assertTrue(response.body!!.string().contains("Example Domain"))}
            }finally{client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
            delay(3500)
            assertTrue("Real Xray traffic statistics",VpnState.status.value.uploaded>0||VpnState.status.value.downloaded>0)
            val probe=Probes.measureDetailed(context,sub.servers,tcpOptions)
            assertNotNull("TCP must carry HTTPS while VPN runs: ${probe[sub.servers.first().id]?.status}",probe[sub.servers.first().id]?.delay)
        }finally{
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            repository.remove(sub.id)
        }
    }
}
