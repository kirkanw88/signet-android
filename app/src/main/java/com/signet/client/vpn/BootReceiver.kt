package com.signet.client.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.signet.client.data.ConnectionLog
import com.signet.client.data.Repository
import kotlinx.coroutines.*
import org.koin.java.KoinJavaComponent.get

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(8000) {
                    val repository = get<Repository>(Repository::class.java)
                    val state = repository.awaitReady()
                    if (state.settings.connectOnBoot && !state.settings.proxyOnly && state.server?.enabled == true &&
                        VpnService.prepare(app) == null && VpnState.status.value.phase == VpnPhase.DISCONNECTED) {
                        app.startForegroundService(Intent(app, SignetVpnService::class.java))
                    }
                }
            } catch (e: Exception) {
                ConnectionLog.add("VPN", "BOOT_START_SKIPPED")
            } finally {
                pending.finish()
            }
        }
    }
}
