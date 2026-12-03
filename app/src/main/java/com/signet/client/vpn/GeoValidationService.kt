package com.signet.client.vpn

import android.app.Service
import android.content.*
import android.os.*
import kotlinx.coroutines.*
import org.json.*
import java.io.File
import kotlin.coroutines.resume

/** Native parse validation is isolated from an active Go/Rust session. No outbound traffic. */
class GeoValidationService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val incoming=Messenger(Handler(Looper.getMainLooper()) { message ->
        if(message.sendingUid!=Process.myUid())return@Handler true
        val reply=message.replyTo?:return@Handler true
        val path=message.data.getString("path")?:return@Handler true
        val domains=message.data.getStringArrayList("domains")?:arrayListOf("geosite:private")
        val ips=message.data.getStringArrayList("ips")?:arrayListOf("geoip:private")
        scope.launch {
            val valid=runCatching {
                val stage=File(path).canonicalFile
                require(stage.parentFile==File(filesDir,"geo-updates").canonicalFile&&stage.name.startsWith("stage-"))
                require(domains.isNotEmpty()&&ips.isNotEmpty()&&domains.size+ips.size<=256)
                require(domains.all { it.startsWith("geosite:")&&it.length<=512 }&&ips.all { it.startsWith("geoip:")&&it.length<=512 })
                val config=JSONObject().put("env",JSONObject().put("xray.location.asset",stage.absolutePath))
                    .put("outbounds",JSONArray().put(JSONObject().put("tag","direct").put("protocol","freedom")))
                    .put("routing",JSONObject().put("rules",JSONArray()
                        .put(JSONObject().put("type","field").put("domain",JSONArray(domains)).put("outboundTag","direct"))
                        .put(JSONObject().put("type","field").put("ip",JSONArray(ips)).put("outboundTag","direct"))))
                NativeCore.call("testXray",JSONObject().put("xrayJson",config.toString()))
                true
            }.getOrDefault(false)
            runCatching { reply.send(Message.obtain(null,1).apply { arg1=if(valid)1 else 0 }) }
        }
        true
    })
    override fun onBind(intent:Intent):IBinder=incoming.binder
    override fun onDestroy() { scope.cancel();super.onDestroy();Process.killProcess(Process.myPid()) }
}

internal suspend fun validateGeo(context:Context,stage:File,requirements:com.signet.core.GeoRequirements=com.signet.core.GeoRequirements.collect(emptySequence())):Boolean=withTimeout(30_000) {
    var bound=false
    var connection:ServiceConnection?=null
    try {
        suspendCancellableCoroutine { continuation ->
            val reply=Messenger(Handler(Looper.getMainLooper()) { message ->
                if(continuation.isActive)continuation.resume(message.arg1==1)
                true
            })
            connection=object:ServiceConnection {
                override fun onServiceConnected(name:ComponentName?,binder:IBinder?) {
                    runCatching { Messenger(binder).send(Message.obtain(null,1).apply {
                        replyTo=reply;data=Bundle().apply {
                            putString("path",stage.absolutePath)
                            putStringArrayList("domains",ArrayList(requirements.domains))
                            putStringArrayList("ips",ArrayList(requirements.ips))
                        }
                    }) }.onFailure { if(continuation.isActive)continuation.resume(false) }
                }
                override fun onServiceDisconnected(name:ComponentName?) { if(continuation.isActive)continuation.resume(false) }
                override fun onBindingDied(name:ComponentName?)=onServiceDisconnected(name)
                override fun onNullBinding(name:ComponentName?)=onServiceDisconnected(name)
            }
            bound=context.bindService(Intent(context,GeoValidationService::class.java),connection!!,Context.BIND_AUTO_CREATE)
            if(!bound)continuation.resume(false)
        }
    } finally { if(bound)connection?.let { runCatching { context.unbindService(it) } } }
}
