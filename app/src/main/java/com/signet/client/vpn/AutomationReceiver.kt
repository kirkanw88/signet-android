package com.signet.client.vpn

import android.content.*
import android.net.VpnService
import android.os.*
import com.signet.client.data.Repository
import com.signet.core.AutomationToken
import kotlinx.coroutines.*
import org.koin.java.KoinJavaComponent.get

object AutomationAccess {
    private fun prefs(context:Context)=context.getSharedPreferences("automation-v1",Context.MODE_PRIVATE)
    fun enabled(context:Context)=prefs(context).getString("capabilityHash",null)!=null
    fun authorize(context:Context,token:String?)=AutomationToken.authorized(token,prefs(context).getString("capabilityHash",null))
    fun enable(context:Context):String=AutomationToken.create().also {
        check(prefs(context).edit().putString("capabilityHash",AutomationToken.hash(it)).commit())
    }
    fun disable(context:Context){check(prefs(context).edit().clear().commit())}
}

/** Explicit opt-in capability; no subscription/configuration/credentials accepted or returned. */
class AutomationReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action!=context.packageName+".AUTOMATION")return
        val authorized=runCatching { AutomationAccess.authorize(context,intent.getStringExtra("token")) }.getOrDefault(false)
        // Unauthorized callers cannot even query status, and receive no response.
        if(!authorized)return
        val command=intent.getStringExtra("command")?:return
        if(command !in setOf("CONNECT","DISCONNECT","TOGGLE","SELECT","STATUS"))return
        @Suppress("DEPRECATION") val reply=runCatching {
            if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra("result",ResultReceiver::class.java)
            else intent.getParcelableExtra<ResultReceiver>("result")
        }.getOrNull()
        val serverId=intent.getStringExtra("serverId")
        val pending=goAsync();val app=context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            var result="OK"
            var selectedId:String?=null
            try {
                withTimeout(8000) {
                    // Recheck after asynchronous dispatch, including user revocation.
                    check(AutomationAccess.authorize(app,intent.getStringExtra("token")))
                    val repository=get<Repository>(Repository::class.java)
                    val state=repository.awaitReady()
                    selectedId=state.selected
                    val status=VpnState.status.value
                    val active=status.tunActive||status.proxyOnly||status.phase in setOf(VpnPhase.CONNECTING,VpnPhase.CONNECTED,VpnPhase.RECONNECTING)
                    when {
                        command=="STATUS" -> Unit
                        command=="DISCONNECT"||(command=="TOGGLE"&&active) -> {
                            if(active)app.startService(Intent(app,SignetVpnService::class.java).setAction("STOP"))
                        }
                        command=="SELECT" -> {
                            val server=state.servers.firstOrNull { it.id==serverId&&it.enabled }
                            if(server==null)result="UNKNOWN_SERVER" else {
                                repository.select(server.id)
                                selectedId=server.id
                                if(active)app.startForegroundService(Intent(app,SignetVpnService::class.java).setAction("SWITCH_SERVER"))
                            }
                        }
                        active -> Unit
                        state.server?.enabled!=true -> result="NO_SERVER"
                        !state.settings.proxyOnly&&VpnService.prepare(app)!=null -> result="CONSENT_REQUIRED"
                        else -> app.startForegroundService(Intent(app,SignetVpnService::class.java).apply {
                            if(state.settings.proxyOnly)action="START_PROXY"
                        })
                    }
                }
            } catch(_:SecurityException) { result="ANDROID_RESTRICTED" }
            catch(_:IllegalStateException) { result="ANDROID_RESTRICTED" }
            catch(_:Exception) { result="UNAVAILABLE" }
            finally {
                val status=VpnState.status.value
                runCatching { reply?.send(if(result=="OK")0 else 1,Bundle().apply {
                    putString("result",result);putString("phase",status.phase.name)
                    putBoolean("tunActive",status.tunActive);putBoolean("proxyOnly",status.proxyOnly)
                    putString("serverId",status.serverId)
                    putString("selectedServerId",selectedId)
                }) }
                pending.finish()
            }
        }
    }
}
