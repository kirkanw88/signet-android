package com.signet.client.vpn

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import com.signet.client.MainActivity
import com.signet.client.data.Repository
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.get

/** Private entry point for trusted widget PendingIntents; never accept arbitrary profile data. */
class VpnControlActivity : ComponentActivity() {
    private var awaitingPermission=false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        awaitingPermission=savedInstanceState?.getBoolean("awaiting_permission")==true
        if(awaitingPermission)return
        when(intent.action) {
            START -> {
                val state = VpnState.status.value
                if(state.phase in setOf(VpnPhase.CONNECTING, VpnPhase.CONNECTED, VpnPhase.RECONNECTING, VpnPhase.DISCONNECTING)) {
                    finish()
                    return
                }
                val permission = VpnService.prepare(this)
                if(permission != null) { awaitingPermission=true;startActivityForResult(permission, 1) }
                else startVpn()
            }
            STOP -> {
                if(VpnState.status.value.phase != VpnPhase.DISCONNECTED || VpnState.status.value.tunActive)
                    startService(Intent(this, SignetVpnService::class.java).setAction("STOP"))
                finish()
            }
            else -> finish()
        }
    }
    private fun startVpn() = lifecycleScope.launch {
        try {
            val state=get<Repository>(Repository::class.java).awaitReady()
            if(VpnState.status.value.phase !in setOf(VpnPhase.DISCONNECTED,VpnPhase.ERROR))return@launch
            if(VpnService.prepare(this@VpnControlActivity)!=null)return@launch
            startForegroundService(Intent(this@VpnControlActivity, SignetVpnService::class.java).apply{if(state.settings.proxyOnly)setAction("START_PROXY")})
        } catch (_: Exception) {
            startActivity(Intent(this@VpnControlActivity, MainActivity::class.java))
        } finally { finish() }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        awaitingPermission=false
        if(requestCode == 1 && resultCode == RESULT_OK && VpnService.prepare(this) == null) startVpn()
        else finish()
    }
    override fun onSaveInstanceState(outState:Bundle) {
        outState.putBoolean("awaiting_permission",awaitingPermission)
        super.onSaveInstanceState(outState)
    }
    companion object {
        const val START = "com.signet.client.action.CONNECT"
        const val STOP = "com.signet.client.action.DISCONNECT"
    }
}
