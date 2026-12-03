package com.signet.client.vpn

import android.net.Network
import com.signet.core.Profiles
import com.signet.core.Server
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** Owned by a single service; shares the native runtime with the system VPN. */
internal class LocalProxyEngine {
    private val owner=Any()
    private var attached=false
    private var client:OkHttpClient?=null
    private var started=false

    @Synchronized fun start(server:Server,network:Network,bootstrapDns:String,
                            assets:File,dns:String,port:Int,user:String,password:String):Int {
        check(!attached)
        require(port in 1024..65535)
        require(user.isNotBlank() && password.isNotBlank())
        NativeCore.attachProxy(owner,bootstrapDns,network)
        attached=true
        try {
            NativeCore.requireStopped()
            // Fail early if another app already owns the requested loopback port.
            java.net.ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1",port)) }
            val metrics=NativeCore.call("getFreePorts",JSONObject().put("count",1)).getJSONArray("ports").getInt(0)
            val config=Profiles.proxyRuntime(server,port,metrics,assets.absolutePath,dns,user,password)
            val payload=JSONObject().put("xrayJson",config.toString())
            NativeCore.call("testXray",payload,metrics)
            started=true // A failed native startup may still need cleanup.
            NativeCore.call("runXray",payload,metrics)
            client=OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",port)))
                .proxyAuthenticator { _,response ->
                    if(response.request.header("Proxy-Authorization")!=null)null
                    else response.request.newBuilder().header("Proxy-Authorization",Credentials.basic(user,password)).build()
                }
                .followRedirects(false).followSslRedirects(false)
                .callTimeout(7,TimeUnit.SECONDS).build()
            return metrics
        } catch(e:Exception) {
            runCatching { stop() }.onFailure { com.signet.client.data.ConnectionLog.add("CORE","STOP_FAILED","PROXY") }
            throw e
        }
    }

    suspend fun healthy(url:String):Boolean {
        val http=synchronized(this){client}?:return false
        val result=ConnectionHealth.check(url,attempts=1,client=http)
        return result.healthy && result.httpCode!=407
    }

    @Synchronized fun stop() {
        if(!attached)return
        try {
            client?.dispatcher?.cancelAll()
            client?.connectionPool?.evictAll()
            client?.dispatcher?.executorService?.shutdown()
            client=null
            if(started) NativeCore.stopAndVerify()
        } finally {
            try { NativeCore.detachProxy(owner) } finally { attached=false;started=false }
        }
    }
}
