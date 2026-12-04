package com.signet.client.vpn

import libXray.LibXray
import org.json.JSONObject

class CoreFailure(val code:String):IllegalStateException("Ошибка ядра: $code")

object NativeCore {
    @Volatile private var protector: android.net.VpnService?=null
    @Volatile private var underlying:android.net.Network?=null
    @Volatile private var proxyOwner: Any?=null
    private var registered=false
    private val listener=libXray.DialerController { fd -> protector?.protect(fd.toInt()) ?: (proxyOwner!=null) }
    private val controller=libXray.DialerController { fd ->
        if(!(protector?.protect(fd.toInt()) ?: (proxyOwner!=null)))false else runCatching {
            underlying?.let { network->android.os.ParcelFileDescriptor.fromFd(fd.toInt()).use{network.bindSocket(it.fileDescriptor)} }
            true
        }.getOrDefault(false)
    }
    @Synchronized fun attach(service: android.net.VpnService,dns: String,network:android.net.Network?=null) {
        check(proxyOwner==null) { "Local proxy owns Xray" }
        protector=service;underlying=network
        // Xray appends callbacks. Register once, otherwise destroyed Services accumulate forever.
        if(!registered){LibXray.registerDialerController(controller);LibXray.registerListenerController(listener);registered=true}
        LibXray.setDNS(controller,dns)
    }
    /** Proxy-only mode has no TUN; the caller must own the runtime and a physical network. */
    @Synchronized fun attachProxy(owner:Any,dns:String,network:android.net.Network) {
        check(protector==null && proxyOwner==null) { "Xray already attached" }
        proxyOwner=owner;underlying=network
        try {
            if(!registered){LibXray.registerDialerController(controller);LibXray.registerListenerController(listener);registered=true}
            LibXray.setDNS(controller,dns)
        } catch(e:Exception) {
            runCatching { LibXray.resetDNS() }
            underlying=null;proxyOwner=null
            throw e
        }
    }
    @Synchronized fun detachProxy(owner:Any) {
        if(proxyOwner!==owner)return
        try { LibXray.resetDNS() } finally { underlying=null;proxyOwner=null }
    }
    @Synchronized fun detach(service: android.net.VpnService) {
        if(protector===service){try { LibXray.resetDNS() } finally { protector=null;underlying=null }}
    }
    @Synchronized fun call(method: String, payload: JSONObject = JSONObject(), metricsPort: Int? = null): JSONObject {
        val response = JSONObject(LibXray.invoke(JSONObject().put("apiVersion", 3).put("method", method).put("payload", payload).toString()))
        if(!response.optBoolean("success")){
            val error=response.optString("error")
            val code=com.signet.core.NativeFailure.classify(method,error,metricsPort)
            val detail=if(code=="GEO_ASSET_ERROR")" detail="+com.signet.core.NativeFailure.geoDetail(error) else ""
            com.signet.client.data.ConnectionLog.add("CORE","NATIVE_FAILED","operation=$method code=$code$detail")
            throw CoreFailure(code)
        }
        return response.optJSONObject("data") ?: JSONObject()
    }

    fun running(): Boolean = call("getXrayState").getBoolean("running")

    @Synchronized fun requireStopped() {
        if(running())throw CoreFailure("CORE_ALREADY_RUNNING")
    }

    @Synchronized fun stopAndVerify() {
        var failed = false
        try { call("stopXray") } catch (_:Exception) { failed=true }
        try { requireStopped() } catch (_:Exception) { failed=true }
        if(failed)throw CoreFailure("CORE_STOP_FAILED")
    }
    fun version(): String = runCatching { call("xrayVersion").getString("version") }.getOrDefault("недоступно")
}
