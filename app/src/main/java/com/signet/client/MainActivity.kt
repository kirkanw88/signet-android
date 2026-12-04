package com.signet.client

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import com.signet.client.ui.SignetScreen

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val gate = VpnPermissionGate()
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        gate.complete(result.resultCode == RESULT_OK && VpnService.prepare(this) == null, ::runRequest, ::permissionDenied)
    }
    private val notification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        savedInstanceState?.getString("vpnAction")?.let { action ->
            gate.restore(VpnRequest(VpnAction.valueOf(action), savedInstanceState.getString("vpnTarget")))
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),navigationBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if(savedInstanceState==null)consume(intent)
        setContent { SignetScreen(model, { requestVpn(it) }, { requestVpn(VpnRequest(VpnAction.CONNECT), automatic = true) }) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); consume(intent) }
    override fun onStart(){super.onStart();com.signet.client.vpn.VpnUiVisibility.visible=true}
    override fun onStop(){com.signet.client.vpn.VpnUiVisibility.visible=false;model.cancelUiProbes();super.onStop()}
    private fun consume(intent: Intent?) {
        if(BuildConfig.SIGNET_ACCOUNT)intent?.data?.takeIf{it.scheme=="com.signet.client"&&it.host=="oauth"&&it.path=="/callback"}?.let{pendingAccount.value=it;intent.data=null;return}
        val raw = if(intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else intent?.data?.let {
            if(it.scheme == BuildConfig.IMPORT_SCHEME && it.host == "import") it.getQueryParameter("url") else it.toString()
        }
        // Imports always require review in the import dialog; external links never start VPN.
        if(!raw.isNullOrBlank() && raw.length<=4*1024*1024) pendingImport.value = raw
        intent?.data=null;intent?.removeExtra(Intent.EXTRA_TEXT)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        gate.pending?.let { request ->
            outState.putString("vpnAction", request.action.name)
            outState.putString("vpnTarget", request.target)
        }
        super.onSaveInstanceState(outState)
    }

    private fun requestVpn(request: VpnRequest, automatic: Boolean = false) {
        if (gate.pending != null) return
        val prepare = VpnService.prepare(this)
        when (gate.offer(request, needsPermission = prepare != null, automatic = automatic)) {
            VpnPermissionDecision.RUN -> runRequest(request)
            VpnPermissionDecision.REQUEST -> {
                try {
                    permission.launch(checkNotNull(prepare))
                } catch (_: android.content.ActivityNotFoundException) {
                    gate.complete(false, ::runRequest, ::permissionDenied)
                }
            }
            VpnPermissionDecision.SKIP -> Unit
        }
    }

    private fun runRequest(request: VpnRequest) {
        when (request.action) {
            VpnAction.CONNECT -> {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) notification.launch(Manifest.permission.POST_NOTIFICATIONS)
                model.start()
            }
            VpnAction.PING_ALL -> model.measure()
            VpnAction.PING_SUBSCRIPTION -> model.measureSubscription(checkNotNull(request.target))
            VpnAction.PING_SERVER -> model.measureServer(checkNotNull(request.target))
        }
    }

    private fun permissionDenied(request: VpnRequest) {
        val message = if (request.action == VpnAction.CONNECT) "Разрешение на VPN не предоставлено"
            else "Для проверки задержки разрешите использование VPN"
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
    companion object { val pendingImport = mutableStateOf<String?>(null);val pendingAccount=mutableStateOf<android.net.Uri?>(null) }
}
