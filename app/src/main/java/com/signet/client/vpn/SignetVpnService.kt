package com.signet.client.vpn

import android.app.*
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicBoolean
import android.net.*
import android.os.*
import androidx.core.app.NotificationCompat
import com.signet.client.MainActivity
import com.signet.client.R
import com.signet.client.data.*
import com.signet.core.Profiles
import com.signet.core.Server
import com.signet.core.TemplateCompatibility
import com.signet.core.AndroidDns
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libXray.*
import okhttp3.*
import org.json.JSONObject
import org.koin.android.ext.android.inject
import java.io.File
import java.net.*
import java.util.concurrent.TimeUnit

enum class VpnPhase { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, DISCONNECTING, ERROR }
internal enum class RecoveryDecision { NONE, CHECK, RECONNECT }
internal fun recoveryDecision(phase: VpnPhase, networkChanged: Boolean, unlocked: Boolean): RecoveryDecision = when {
    phase == VpnPhase.CONNECTED && networkChanged -> RecoveryDecision.RECONNECT
    phase == VpnPhase.RECONNECTING && networkChanged -> RecoveryDecision.RECONNECT
    phase == VpnPhase.CONNECTED && unlocked -> RecoveryDecision.CHECK
    phase == VpnPhase.ERROR && (networkChanged || unlocked) -> RecoveryDecision.RECONNECT
    else -> RecoveryDecision.NONE
}
data class VpnStatus(val phase: VpnPhase = VpnPhase.DISCONNECTED, val serverId: String? = null, val since: Long = 0, val uploaded: Long = 0, val downloaded: Long = 0, val error: String? = null,val tunActive:Boolean=false,val uploadRate:Long=0,val downloadRate:Long=0,val proxyOnly:Boolean=false)
internal class ProxyAccess(val port:Int,val username:String,val password:String) {
    override fun toString()="ProxyAccess(port=$port)"
}
object VpnState {
    val status = MutableStateFlow(VpnStatus())
    internal val proxyAccess = MutableStateFlow<ProxyAccess?>(null)
}

class SignetVpnService : VpnService() {
    companion object {
        // A Service can be recreated before the old blocking native call returns.
        // The owner survives that Java Service lifetime inside this process.
        private val sessionMutex=Mutex()
        private var sessionOwner:SignetVpnService?=null
    }
    private val repository: Repository by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = sessionMutex
    private var tun: ParcelFileDescriptor? = null
    private var monitor: Job? = null
    private var connectJob: Job? = null
    private val commandGeneration=java.util.concurrent.atomic.AtomicLong()
    private var runningGeneration=0L
    private var latestStartId=0
    @Volatile private var requested = false
    private var retryCount = 0
    @Volatile private var permanentFailure = false
    private var metricsPort = 0
    private var geoLease:GeoAssets.Lease?=null
    private val localProxy=LocalProxyEngine()
    @Volatile private var proxySession=false
    private val proxyPassword=java.util.UUID.randomUUID().toString()
    @Volatile private var explicitProxyRequest=false
    @Volatile private var engine: CoreEngine = LibXrayEngine()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { changedNetwork() }
        override fun onLost(network: Network) { changedNetwork() }
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) { changedNetwork() }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { changedNetwork() }
    }
    private var networkJob: Job? = null
    private val recoveryEvents = Channel<Unit>(Channel.CONFLATED)
    private val unlockPending = AtomicBoolean(false)
    private var attemptedNetwork: Network? = null
    private var attemptedLink: String? = null
    private fun recoveryEnabled() = !com.signet.client.BuildConfig.SIGNET_ACCOUNT || repository.state.value.settings.reconnect
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT && requested) {
                unlockPending.set(true)
                changedNetwork()
            }
        }
    }
    private fun changedNetwork() {
        if (requested && !permanentFailure) recoveryEvents.trySend(Unit)
    }
    // Coalesce network callbacks; never cancel a native core start because another
    // callback arrives. The mutex also waits for initial startup to finish.
    private suspend fun recoverAfterEvents() {
        for (event in recoveryEvents) {
            delay(1200)
            while (recoveryEvents.tryReceive().isSuccess) { /* coalesce */ }
            val unlock = unlockPending.getAndSet(false)
            val generation=commandGeneration.get()
            val recover = mutex.withLock {
                if (generation!=commandGeneration.get() || !requested || permanentFailure || !recoveryEnabled()) return@withLock false
                val physical = physicalNetwork()
                if(physical==null) {
                    // Keep the existing TUN as a leak guard, but do not claim connectivity
                    // or spend the retry budget while airplane mode has removed every link.
                    networkJob?.cancel();networkJob=null
                    stopCore(closeTun=false)
                    if(generation!=commandGeneration.get()||!requested)return@withLock false
                    attemptedNetwork=null;attemptedLink=null
                    VpnState.status.update { it.copy(phase=VpnPhase.RECONNECTING,error=null,tunActive=tun!=null,uploadRate=0,downloadRate=0) }
                    notification("Ожидание сети…")
                    return@withLock false
                }
                val phase = VpnState.status.value.phase
                val changed = physical != attemptedNetwork || NetworkIdentity.link(connectivity,physical) != attemptedLink
                when (recoveryDecision(phase, changed, unlock)) {
                    RecoveryDecision.NONE -> false
                    RecoveryDecision.RECONNECT -> true
                    RecoveryDecision.CHECK -> {
                        val running = runCatching { engine.running() }.getOrDefault(false)
                        running.not() || !(if(proxySession) localProxy.healthy(repository.state.value.settings.connectionCheckUrl) else ConnectionHealth.check(
                            repository.state.value.settings.connectionCheckUrl,
                            attempts = 1, throughTunnel = true, tunnelDnsAddress = engine.dnsAddress
                        ).healthy)
                    }
                }
            }
            if (recover && generation==commandGeneration.get() && requested && !permanentFailure && recoveryEnabled()) {
                // Existing retries can finish first; do not cancel a job inside reconnect().
                if (networkJob?.isActive == true && VpnState.status.value.phase != VpnPhase.CONNECTED) continue
                retryCount = 0
                ConnectionLog.add("VPN", "RECOVERY_EVENT", if (unlock) "UNLOCK" else "NETWORK")
                reconnect(generation)
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("vpn", "VPN-соединение", NotificationManager.IMPORTANCE_LOW))
        connectivity.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), networkCallback)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))
        scope.launch { recoverAfterEvents() }
        scope.launch(Dispatchers.Main.immediate) {
            VpnState.status.map { Triple(it.phase,it.tunActive,it.proxyOnly) }.distinctUntilChanged().collect {
                runCatching { VpnWidget.update(this@SignetVpnService) }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId=startId
        if(intent?.action=="SWITCH_SERVER" && !requested) {stopSelf(startId);return START_NOT_STICKY}
        val generation=commandGeneration.incrementAndGet()
        if (intent?.action == "STOP") {
            ConnectionLog.add("VPN","STOP_REQUESTED")
            requested = false; connectJob?.cancel(); networkJob?.cancel()
            VpnState.status.update { it.copy(phase=VpnPhase.DISCONNECTING) }
            scope.launch { mutex.withLock {
                if(generation!=commandGeneration.get())return@withLock
                if(!stopCore())reportStopFailure()
                if(!requested) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(startId) }
            } }
            return START_NOT_STICKY
        }
        if(intent?.action!="SWITCH_SERVER") explicitProxyRequest = intent?.action == "START_PROXY"
        try {notification("Подключение…")}
        catch(error:Exception) {
            requested=false;connectJob?.cancel();networkJob?.cancel()
            ConnectionLog.add("VPN","FOREGROUND_START_REJECTED",error.javaClass.simpleName)
            scope.launch { mutex.withLock {
                if(generation!=commandGeneration.get())return@withLock
                val old=sessionOwner
                val stopped=old?.stopCore()?:true
                if(stopped){
                    sessionOwner=this@SignetVpnService
                    VpnState.status.value=VpnStatus(VpnPhase.ERROR,error="Android не разрешил запуск службы. Откройте приложение и разрешите VPN.")
                }else reportStopFailure()
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)
            } }
            return START_NOT_STICKY
        }
        requested = true; retryCount = 0; permanentFailure = false
        connectJob?.cancel(); networkJob?.cancel()
        connectJob = scope.launch { repository.awaitReady(); reconnect(generation) }
        // Never restart a proxy session as a VPN after process death.
        return if(explicitProxyRequest) START_NOT_STICKY else START_STICKY
    }
    private suspend fun reconnect(generation:Long=commandGeneration.get()) = mutex.withLock {
        if (generation!=commandGeneration.get() || !requested || permanentFailure) return@withLock
        runningGeneration=generation
        val priorOwner=sessionOwner
        if(priorOwner!=null&&priorOwner!==this&&!priorOwner.stopCore()){
            reportStopFailure()
            return@withLock
        }
        sessionOwner=this
        val current = VpnState.status.value
        val recovering=current.tunActive||current.phase in setOf(VpnPhase.CONNECTED,VpnPhase.RECONNECTING)
        VpnState.status.value = VpnStatus(if(recovering) VpnPhase.RECONNECTING else VpnPhase.CONNECTING,tunActive=tun!=null,proxyOnly=explicitProxyRequest)
        ConnectionHealth.clear()
        if(!stopCore(closeTun=false)){
            reportStopFailure()
            return@withLock
        }
        currentCoroutineContext().ensureActive()
        if(generation!=commandGeneration.get()||!requested)return@withLock
        val saved = repository.state.value.server
        ConnectionLog.add("VPN","CONNECT_REQUESTED")
        if (saved == null) { fail("Добавьте подписку и выберите сервер"); return@withLock }
        var selected:Server=saved
        if(com.signet.core.TransportChecks.requiresOAuthConsent(JSONObject(selected.config))&&!repository.allowsOAuth(selected.id)){fail("Для XDrive OAuth требуется согласие при повторном импорте подписки");return@withLock}
        if (!selected.enabled) { fail("Сервер отключён в подписке"); return@withLock }
        val connectionStarted=SystemClock.elapsedRealtime()
        var startupStage="настройка TUN"
        try {
            val settings = repository.state.value.settings
            if(explicitProxyRequest!=settings.proxyOnly) {
                permanentFailure=true
                fail("Режим подключения изменён. Подключитесь повторно из приложения.")
                return@withLock
            }
            selected=com.signet.core.RoutingPresets.apply(selected,settings.routingPreset)
            val useProxy=explicitProxyRequest && settings.proxyOnly && Build.VERSION.SDK_INT>=29 && !isAlwaysOn && !isLockdownEnabled
            if(explicitProxyRequest && !useProxy) { permanentFailure=true; fail("Proxy Only недоступен при Always-on VPN или ограничениях Android"); return@withLock }
            engine = EngineFactory.create(com.signet.client.BuildConfig.SIGNET_ACCOUNT&&!useProxy&&settings.preferRustCore)
            ConnectionLog.add("CORE", "SELECTED", engine.name)
            require(TemplateCompatibility.numericAddress(settings.dns)) { "Укажите IP DNS-сервера" }
            val physical=physicalNetwork()?:error("Нет доступной сети")
            attemptedNetwork = physical
            attemptedLink = NetworkIdentity.link(connectivity,physical)
            val linkDns=connectivity.getLinkProperties(physical)?.dnsServers.orEmpty()
            val bootstrap=linkDns.firstOrNull{it is Inet4Address}?:linkDns.firstOrNull()
            val dns=bootstrap?.hostAddress?:settings.dns
            ConnectionLog.add("DNS","BOOTSTRAP",if(bootstrap!=null)"NETWORK"else"FALLBACK")
            if(useProxy) {
                geoLease=GeoAssets.acquire(this,settings.geoAutoUpdate)
                val assetDir=geoLease!!.directory
                startupStage="запуск локального прокси"
                // Mode changes require an explicit start; system VPN starts never select proxy mode.
                runCatching { tun?.close() };tun=null
                proxySession=true
                metricsPort=localProxy.start(selected,physical,if(dns.contains(':'))"[$dns]:53"else"$dns:53",assetDir,settings.dns,settings.proxyPort,"signet",proxyPassword)
                startupStage="проверка HTTPS"
                check(localProxy.healthy(settings.connectionCheckUrl))
                currentCoroutineContext().ensureActive()
                if(!requested){stopCore();return@withLock}
                VpnState.proxyAccess.value=ProxyAccess(settings.proxyPort,"signet",proxyPassword)
                VpnState.status.value=VpnStatus(VpnPhase.CONNECTED,selected.id,SystemClock.elapsedRealtime(),proxyOnly=true)
                repository.success(selected.id)
                notification("Proxy Only · 127.0.0.1:"+settings.proxyPort)
                monitor=scope.launch { watch(selected) }
                return@withLock
            }
            startupStage="подготовка конфигурации"
            val preparedStarted=SystemClock.elapsedRealtime()
            engine.prepare(selected, settings.dns, physical)
            ConnectionLog.elapsed("CORE","PREPARE_DURATION",preparedStarted)
            ConnectionLog.add("CORE","CONFIG_PREPARED")
            startupStage="настройка TUN"
            engine.attach(this,if(dns.contains(':'))"[$dns]:53"else"$dns:53",physical)
            val builder = Builder().setSession("Signet VPN").setMtu(1500).addAddress("172.19.0.1", 30).addRoute("0.0.0.0", 0)
                .addAddress("fdfe:dcba:9876::1", 126).addRoute("::", 0).addDnsServer(engine.dnsAddress)
                .setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
            // Rust SDK protects sockets but does not bind them to a specific Android Network.
            builder.setUnderlyingNetworks(if (engine is LibXrayEngine) arrayOf(physical) else null)
            if (com.signet.client.data.NeededApps.enabled(settings)) {
                val automatic = com.signet.client.data.NeededApps.automaticPackages(packageManager)
                val allowed = com.signet.client.data.NeededApps.tunnelPackages(settings, automatic, packageName) {
                    runCatching { packageManager.getApplicationInfo(it, 0) }.isSuccess
                }
                // Signet's own UID stays in the allowlist even when no other app qualifies.
                // Android blocks apps outside the list when Always-on lockdown is enabled.
                builder.addAllowedApplication(packageName)
                for (app in allowed - packageName) {
                    try {
                        builder.addAllowedApplication(app)
                    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                        // The app may have been uninstalled after discovery.
                    }
                }
            } else when (settings.appMode) {
                "include" -> {
                    require(settings.packages.isNotEmpty()) { "Выберите приложения для VPN" }
                    val visible=settings.packages.filter { runCatching { packageManager.getApplicationInfo(it,0) }.isSuccess }
                    require(visible.isNotEmpty()) { "Выбранные приложения удалены или недоступны в этом профиле Android" }
                    visible.forEach(builder::addAllowedApplication)
                    // Needed for the through-TUN connectivity check and diagnostics.
                    builder.addAllowedApplication(packageName)
                }
                "exclude" -> settings.packages.filter { it != packageName && runCatching { packageManager.getApplicationInfo(it,0) }.isSuccess }.forEach(builder::addDisallowedApplication)
            }
            metricsPort = engine.freeMetricsPort()
            startupStage="проверка конфигурации"
            val preparedAssets=GeoAssets.acquireValidated(this,settings.geoAutoUpdate) { directory ->
                engine.validatePrepared(directory)
                engine.validateBeforeTun(selected,directory,settings.dns,metricsPort)
            }
            geoLease=preparedAssets
            val assetDir=preparedAssets.directory
            startupStage="настройка TUN"
            val previousTun=tun
            currentCoroutineContext().ensureActive()
            if(generation!=commandGeneration.get()||!requested){stopCore(closeTun=false);return@withLock}
            tun = builder.establish() ?: throw CoreFailure("TUN_FD_ERROR")
            ConnectionLog.add("VPN","TUN_ESTABLISHED")
            runCatching { previousTun?.close() }
            startupStage="запуск ядра"
            currentCoroutineContext().ensureActive()
            if(generation!=commandGeneration.get()||!requested){stopCore(closeTun=false);return@withLock}
            val descriptor=tun ?: throw CoreFailure("TUN_FD_ERROR")
            try { android.system.Os.fcntlInt(descriptor.fileDescriptor,android.system.OsConstants.F_GETFD,0) }
            catch (_:android.system.ErrnoException) { throw CoreFailure("TUN_FD_ERROR") }
            engine.start(EngineSession(this, physical, dns, selected, descriptor.fd, assetDir, settings.dns, metricsPort))
            ConnectionLog.add("DNS","XRAY_BRIDGE_READY")
            ConnectionLog.add("CORE","STARTED")
            // A running Go instance alone is insufficient: require real HTTPS over the selected outbound.
            startupStage="проверка HTTPS"
            // Android updates VPN routes/DNS asynchronously after establish(). Allow bounded warm-up retries.
            delay(300)
            check(ConnectionHealth.check(settings.connectionCheckUrl,throughTunnel=true,tunnelDnsAddress=engine.dnsAddress).healthy)
            currentCoroutineContext().ensureActive()
            if (!requested) { stopCore(); return@withLock }
            VpnState.status.value = VpnStatus(VpnPhase.CONNECTED, selected.id, SystemClock.elapsedRealtime(),tunActive=true)
            repository.success(selected.id)
            notification("Подключено · ${if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)selected.countryName else com.signet.core.DisplayText.clean(selected.name)}")
            ConnectionLog.add("VPN","CONNECTED")
            ConnectionLog.elapsed("VPN","CONNECT_DURATION",connectionStarted)
            monitor = scope.launch { watch(selected) }
        } catch (e: CancellationException) { stopCore(closeTun=false); throw e }
        catch (e: Exception) {
            if(generation!=commandGeneration.get()||!currentCoroutineContext().isActive) {
                stopCore(closeTun=false);currentCoroutineContext().ensureActive();return@withLock
            }
            ConnectionLog.add("VPN","CONNECT_FAILED",ConnectionHealth.category(e))
            ConnectionLog.elapsed("VPN","FAILED_DURATION",connectionStarted)
            if(e is CoreFailure && (e.code.endsWith("_UNSUPPORTED") || e.code.endsWith("_INVALID_CONFIG") || e.code in setOf("INVALID_CONFIG","GEO_ASSET_ERROR","RUST_INVALID_PROFILE","RUST_UNRENDERED_TEMPLATE","RUST_SDK_LINKAGE","RUST_CREATE_INVALID_CONFIG","RUST_START_INVALID_CONFIG"))) {
                permanentFailure=true
                networkJob?.cancel()
                ConnectionLog.add("VPN","RETRY_SUPPRESSED","CONFIGURATION")
            }
            stopCore(closeTun=false)
            fail(if(startupStage=="проверка HTTPS")"${ConnectionHealth.latest.value?.description?:"HTTPS недоступен"}. Откройте диагностику в настройках."
                else "Не удалось подключиться: $startupStage (${if(e is CoreFailure)e.code else e.javaClass.simpleName}). Проверьте подписку и доступность сервера.")
        }
    }
    private suspend fun watch(server: Server) {
        val client = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).callTimeout(2, TimeUnit.SECONDS).build()
        val traffic=com.signet.core.TrafficMeter()
        var nextHealth=SystemClock.elapsedRealtime()+30_000;var failures=0
        var nextStats=0L
        try {
            while (currentCoroutineContext().isActive && requested) {
                delay(3000)
                val keepWatching=mutex.withLock {
                // A cancelled watchdog must never stop the replacement session.
                currentCoroutineContext().ensureActive()
                if(!requested || VpnState.status.value.phase!=VpnPhase.CONNECTED)return@withLock false
                if (!runCatching { engine.running() }.getOrDefault(false)) {
                    stopCore(closeTun=false)
                    fail("Ядро VPN остановилось")
                    return@withLock false
                }
                if(SystemClock.elapsedRealtime()>=nextHealth) {
                    val reachable=if(proxySession)localProxy.healthy(repository.state.value.settings.connectionCheckUrl)else ConnectionHealth.check(repository.state.value.settings.connectionCheckUrl,attempts=1,throughTunnel=true,tunnelDnsAddress=engine.dnsAddress).healthy
                    failures=if(reachable)0 else failures+1;nextHealth=SystemClock.elapsedRealtime()+30_000
                    if(reachable)retryCount=0
                    if(failures>=3){stopCore(closeTun=false);fail("VPN перестал передавать HTTPS-трафик");return@withLock false}
                }
                val now=SystemClock.elapsedRealtime()
                if(now<nextStats)return@withLock true
                val interactive=getSystemService(PowerManager::class.java).isInteractive
                nextStats=now+if(interactive&&VpnUiVisibility.visible)3000L else 15000L
                runCatching {
                    val nativeTraffic=engine.traffic()
                    if(nativeTraffic!=null){
                        val rates=traffic.sample(nativeTraffic.uploaded,nativeTraffic.downloaded,SystemClock.elapsedRealtime())
                        VpnState.status.update{it.copy(uploaded=nativeTraffic.uploaded,downloaded=nativeTraffic.downloaded,uploadRate=rates.upload,downloadRate=rates.download)}
                        return@runCatching
                    }
                    client.newCall(Request.Builder().url("http://127.0.0.1:$metricsPort/debug/vars").build()).execute().use { response ->
                        val raw = response.body?.byteStream()?.use { String(it.readLimited(512*1024),Charsets.UTF_8) } ?: return@use
                        val all=JSONObject(raw).optJSONObject("stats")?:return@use
                        val inbound=all.optJSONObject("inbound")?.optJSONObject(TemplateCompatibility.inboundTag(JSONObject(server.config)))
                        val stats=all.optJSONObject("outbound")
                        val tags=if(stats==null)emptyList()else if(server.isAuto||server.outboundTag.isEmpty())stats.keys().asSequence().toList()else listOf(server.outboundTag)
                        val uploaded=(inbound?.optLong("uplink")?:tags.sumOf{stats?.optJSONObject(it)?.optLong("uplink")?:0L}).coerceAtLeast(0)
                        val downloaded=(inbound?.optLong("downlink")?:tags.sumOf{stats?.optJSONObject(it)?.optLong("downlink")?:0L}).coerceAtLeast(0)
                        val rates=traffic.sample(uploaded,downloaded,SystemClock.elapsedRealtime())
                        VpnState.status.update{it.copy(uploaded=uploaded,downloaded=downloaded,uploadRate=rates.upload,downloadRate=rates.download)}
                    }
                }
                true
                }
                if(!keepWatching)break
            }
        } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }
    private fun physicalNetwork():Network? {
        fun eligible(network:Network)=connectivity.getNetworkCapabilities(network)?.let{it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&!it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}==true
        connectivity.activeNetwork?.takeIf(::eligible)?.let{return it}
        return connectivity.allNetworks.filter(::eligible).sortedByDescending{network->
            val caps=connectivity.getNetworkCapabilities(network)
            (if(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true)2 else 0)+(if(caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true)1 else 0)
        }.firstOrNull()
    }
    private fun fail(message: String) {
        if(!requested||runningGeneration!=commandGeneration.get())return
        VpnState.status.value = VpnStatus(VpnPhase.ERROR, error = message,tunActive=tun!=null,proxyOnly=explicitProxyRequest)
        notification(message)
        if(requested && !permanentFailure && recoveryEnabled() && retryCount<3) {
            retryCount++;networkJob?.cancel()
            val generation=runningGeneration
            networkJob=scope.launch { delay(2_000L shl (retryCount-1));if(requested)reconnect(generation) }
        }
        if (!recoveryEnabled()) { requested = false;if(tun==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()} }
    }
    private fun notification(text: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SignetVpnService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "vpn").setSmallIcon(R.drawable.ic_notification).setContentTitle(if(explicitProxyRequest)"Signet Proxy Only" else "Signet VPN").setContentText(text)
            .setContentIntent(open).setOngoing(true).setSilent(true).addAction(0, "Отключить", stop).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) else startForeground(1, n)
    }
    private fun reportStopFailure() {
        VpnState.status.value=VpnStatus(VpnPhase.ERROR,error="Ядро не подтвердило остановку (CORE_STOP_FAILED)",tunActive=tun!=null)
    }

    // Called with sessionMutex held. An old service may release its own Android
    // objects but must never stop the replacement service's native singleton.
    private fun stopCore(closeTun:Boolean=true):Boolean {
        monitor?.cancel(); monitor = null
        var stopped=true
        if(sessionOwner===this) {
            VpnState.proxyAccess.value=null
            stopped=runCatching { if(proxySession)localProxy.stop() else engine.stop(this) }.onFailure {
                ConnectionLog.add("CORE","STOP_FAILED","CORE_STOP_FAILED")
            }.isSuccess
        }
        proxySession=false
        runCatching { geoLease?.close() }.onFailure { ConnectionLog.add("GEO","LEASE_CLOSE_FAILED") }
        geoLease=null
        if(closeTun){
            runCatching {tun?.close()}.onFailure { ConnectionLog.add("VPN","TUN_CLOSE_FAILED","TUN_FD_ERROR") }
            tun=null
        }
        return stopped
    }
    override fun onRevoke() {
        val generation=commandGeneration.incrementAndGet();val revokedStartId=latestStartId
        requested=false;connectJob?.cancel();networkJob?.cancel()
        scope.launch { mutex.withLock {
            if(generation==commandGeneration.get()) {
                if(stopCore())VpnState.status.value=VpnStatus() else reportStopFailure()
                stopSelf(revokedStartId)
            }
        } }
    }
    override fun onDestroy() {
        requested = false; recoveryEvents.close(); scope.cancel(); runCatching { unregisterReceiver(unlockReceiver) }; runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        // Do not race native startup/HTTPS from the main thread or block it with runBlocking.
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                if(sessionOwner===this@SignetVpnService || sessionOwner==null) {
                    if(!stopCore())reportStopFailure()
                    val last=VpnState.status.value
                    sessionOwner=null
                    ConnectionLog.flush()
                    VpnState.status.value=if(last.phase==VpnPhase.ERROR)last.copy(tunActive=false,proxyOnly=false,uploadRate=0,downloadRate=0)else VpnStatus()
                    runCatching { VpnWidget.update(this@SignetVpnService) }
                }
            }
        }
        super.onDestroy()
    }
}
