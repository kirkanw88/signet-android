package com.signet.client

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.signet.client.data.*
import com.signet.client.vpn.*
import com.signet.core.Profiles
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.java.KoinJavaComponent.get
import okhttp3.*
import java.util.concurrent.TimeUnit

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val mobileAccount=if(BuildConfig.SIGNET_ACCOUNT)MobileAccount(app)else null
    val account:MobileAccount get()=checkNotNull(mobileAccount){"Аккаунт Signet недоступен в этой редакции"}
    val installer=NativeUpdater(app,viewModelScope)
    val accountPage=MutableStateFlow<String?>(null)
    fun openAccount(page:String="account"){if(BuildConfig.SIGNET_ACCOUNT)accountPage.value=page}
    val updates=AppUpdates(app)
    init { viewModelScope.launch(Dispatchers.IO){runCatching{updates.restore()}} }
    fun checkUpdates(automatic:Boolean=false){viewModelScope.launch(Dispatchers.IO){try{val result=updates.check(automatic);if(!automatic){updates.state.value.available?.let(installer::offer);if(result.isNotBlank())repository.notify(result)}}catch(e:CancellationException){throw e}catch(e:Exception){if(!automatic)repository.notify("Не удалось проверить обновления")}}}
    fun dismissUpdate(){viewModelScope.launch(Dispatchers.IO){updates.dismiss()}}
    override fun onCleared(){
        // Closing a pooled TLS socket may write close_notify. The ViewModel's
        // scope is already cancelled here, so use the app-owned IO scope.
        repository.scope.launch {
            runCatching { installer.close() }.onFailure { ConnectionLog.add("APP","INSTALLER_CLOSE_FAILED") }
            runCatching { mobileAccount?.close() }.onFailure { ConnectionLog.add("APP","ACCOUNT_CLOSE_FAILED") }
            runCatching { updates.close() }.onFailure { ConnectionLog.add("APP","UPDATES_CLOSE_FAILED") }
        }
        super.onCleared()
    }
    val repository: Repository = get(Repository::class.java)
    val state = repository.state
    val vpn = VpnState.status.asStateFlow()
    private val _probing = MutableStateFlow(false); val probing = _probing.asStateFlow()
    private val _probingIds=MutableStateFlow<Set<String>>(emptySet());val probingIds=_probingIds.asStateFlow()
    private val _refreshing=MutableStateFlow(false);val refreshing=_refreshing.asStateFlow()
    private val _diagnostic = MutableStateFlow(""); val diagnostic = _diagnostic.asStateFlow()
    private var probeJob: Job? = null
    fun import(text: String, ageKey: String = "",allowXDriveOAuth:Boolean=false) { viewModelScope.launch(Dispatchers.IO) { repository.import(com.signet.core.ImportReview.normalize(text),ageKey=ageKey,allowXDriveOAuth=allowXDriveOAuth) } }
    private var selectionJob: Job? = null
    fun select(id: String) = select(id, reconnect=false)
    private fun select(id: String, reconnect:Boolean) {
        selectionJob?.cancel()
        selectionJob = viewModelScope.launch {
            val before = vpn.value
            val active = before.phase in listOf(VpnPhase.CONNECTED,VpnPhase.CONNECTING,VpnPhase.RECONNECTING) ||
                (before.phase == VpnPhase.ERROR && (before.tunActive || before.proxyOnly))
            if(state.value.selected!=id)repository.select(id)
            if (state.value.selected != id) return@launch
            if (active && (reconnect || before.serverId != id || before.phase == VpnPhase.ERROR)) {
                probeJob?.cancelAndJoin()
                ensureActive()
                if (vpn.value.phase != VpnPhase.DISCONNECTING && vpn.value.phase != VpnPhase.DISCONNECTED) {
                    ConnectionLog.add("VPN","SWITCH_REQUESTED")
                    getApplication<Application>().startForegroundService(Intent(getApplication(), SignetVpnService::class.java).setAction("SWITCH_SERVER"))
                }
            }
        }
    }
    fun selectAuto() {
        val selectedSubscription=state.value.subscriptions.firstOrNull { sub->sub.servers.any { it.id==state.value.selected } }
        val available=selectedSubscription?.servers?.firstOrNull { it.isAuto&&it.enabled }
        if(available!=null)select(available.id)
        else repository.notify(if(selectedSubscription==null)"Сначала выберите подписку" else "В выбранной подписке нет серверного профиля AUTO")
    }
    fun favorite(id: String) { viewModelScope.launch { repository.favorite(id) } }
    fun remove(id: String) { viewModelScope.launch { if(!BuildConfig.SIGNET_ACCOUNT&&state.value.subscriptions.firstOrNull{it.id==id}?.servers?.any{it.id==vpn.value.serverId}==true)stop();repository.remove(id) } }
    private val _refreshingSubscriptions=MutableStateFlow<Set<String>>(emptySet());val refreshingSubscriptions=_refreshingSubscriptions.asStateFlow()
    fun pinSubscription(id:String){viewModelScope.launch{repository.pinSubscription(id)}}
    fun toggleSubscription(id:String){viewModelScope.launch{repository.toggleSubscription(id)}}
    fun refreshSubscription(id:String){
        if(id in _refreshingSubscriptions.value)return
        _refreshingSubscriptions.update{it+id}
        viewModelScope.launch(Dispatchers.IO){try{repository.refreshSubscription(id)}finally{_refreshingSubscriptions.update{it-id}}}
    }
    fun measureSubscription(id:String){measure(subscriptionId=id)}
    fun measureServer(id:String){if((!_probing.value||automaticProbe) && vpn.value.phase !in listOf(VpnPhase.CONNECTING,VpnPhase.RECONNECTING,VpnPhase.DISCONNECTING))measure(serverId=id)}
    fun refresh() { if(_refreshing.value)return;_refreshing.value=true;viewModelScope.launch(Dispatchers.IO) {try{repository.refreshAll()}finally{_refreshing.value=false}} }
    fun save(s: Settings) { viewModelScope.launch { runCatching { s.probes.validated();repository.settings(s) }.onFailure { repository.notify("Проверьте настройки: HTTPS URL, таймаут и допустимые ограничения") } } }
    internal fun saveAppRouting(mode: String, selected: Set<String>, previous: Set<String>? = null) {
        viewModelScope.launch {
            val current = state.value.settings
            val updated = if (previous != null) NeededApps.withSelection(current, previous, selected)
                else current.copy(appMode = mode, packages = selected)
            if (updated == current) return@launch
            repository.settings(updated)
            state.value.selected?.let { select(it, reconnect = true) }
        }
    }

    fun saveRoutingPreset(preset:String) { viewModelScope.launch {
        val settings=state.value.settings
        if(settings.routingPreset==preset)return@launch
        repository.settings(settings.copy(routingPreset=preset))
        state.value.selected?.let { select(it,reconnect=true) }
    } }
    fun reset(full:Boolean) { viewModelScope.launch {
        try {
            probeJob?.cancelAndJoin()
            if(vpn.value.phase != VpnPhase.DISCONNECTED || vpn.value.tunActive) {
                stop()
                withTimeout(10000) { vpn.first { it.phase == VpnPhase.DISCONNECTED && !it.tunActive } }
            }
            withContext(Dispatchers.IO) { repository.reset(full) }
            _diagnostic.value = ""
        } catch(e:CancellationException) { throw e }
          catch(e:Exception) { repository.notify("Не удалось выполнить сброс") }
    } }
    fun start() { viewModelScope.launch {
        probeJob?.cancelAndJoin()
        val app=getApplication<Application>()
        val proxy=state.value.settings.proxyOnly
        if(proxy && android.os.Build.VERSION.SDK_INT<29){repository.notify("Proxy Only требует Android 10 или новее");return@launch}
        if(android.net.VpnService.prepare(app)!=null){repository.notify("Необходимо разрешение Android VPN");return@launch}
        try {
            app.startForegroundService(Intent(app,SignetVpnService::class.java).apply{if(proxy)setAction("START_PROXY")})
        } catch(e:Exception){repository.notify("Не удалось запустить службу подключения")}
    } }
    fun stop() { selectionJob?.cancel(); getApplication<Application>().startService(Intent(getApplication(), SignetVpnService::class.java).setAction("STOP")) }
    private var automaticProbe=false
    fun cancelAutoProbes(){if(automaticProbe)probeJob?.cancel()}
    fun cancelUiProbes(){probeJob?.cancel()}
    fun measure(onlySelected: Boolean = false,automatic:Boolean=false,subscriptionId:String?=null,serverId:String?=null) {
        if (android.net.VpnService.prepare(getApplication<Application>()) != null) return
        val previous=probeJob
        if (_probing.value) {
            if(automatic)return
            previous?.cancel()
            if(!automaticProbe)return
        }
        _probing.value=true
        automaticProbe=automatic
        probeJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            _probing.value = true
            automaticProbe=automatic
            try {
                val snapshot = repository.awaitReady()
                if (android.net.VpnService.prepare(getApplication<Application>()) != null) return@launch
                val options=snapshot.settings.effectiveProbes().validated()
                val targets=if(serverId!=null)snapshot.servers.filter{it.id==serverId&&it.enabled}else if(subscriptionId!=null)snapshot.subscriptions.firstOrNull{it.id==subscriptionId}?.servers.orEmpty().filter{it.enabled}else if(onlySelected)listOfNotNull(snapshot.server)else snapshot.servers.filter{it.enabled}
                val eligible=targets.filter { !com.signet.core.TransportChecks.requiresOAuthConsent(org.json.JSONObject(it.config))||repository.allowsOAuth(it.id) }
                val now=System.currentTimeMillis()
                // Cache only successful automatic measurements, not manual checks or errors.
                val network=NetworkIdentity.current(getApplication())
                val fingerprints=eligible.associate { it.id to repository.probeFingerprint(it,snapshot.settings,network) }
                val allowed=eligible.filterNot { automatic && repository.freshProbe(it,now,snapshot.settings,network) }
                    .sortedByDescending { it.id==snapshot.selected }
                targets.filterNot{it in eligible}.forEach{repository.measurement(it.id,null,options.mode.name,"CONSENT_REQUIRED")}
                if(allowed.isEmpty())return@launch
                if(!BuildConfig.SIGNET_ACCOUNT) {
                    // A rolling queue, not a barrier between groups. Each worker owns its native process.
                    val queue=kotlinx.coroutines.channels.Channel<com.signet.core.Server>(capacity=allowed.size.coerceAtLeast(1))
                    allowed.forEach { check(queue.trySend(it).isSuccess) }
                    queue.close()
                    _probingIds.value=allowed.map{it.id}.toSet()
                    coroutineScope {
                        val app=getApplication<Application>()
                        val manager=app.getSystemService(android.app.ActivityManager::class.java)
                        val power=app.getSystemService(android.os.PowerManager::class.java)
                        fun capacity():Int {
                            val memory=android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
                            return ProbeConcurrency.limit(options.parallelism,allowed.size,memory.availMem,memory.threshold,
                                Runtime.getRuntime().availableProcessors(),manager.isLowRamDevice,power.isPowerSaveMode,automatic,memory.lowMemory)
                        }
                        val workerLimit=capacity()
                        val budget=java.util.concurrent.atomic.AtomicInteger(workerLimit)
                        val lastBudgetCheck=java.util.concurrent.atomic.AtomicLong(android.os.SystemClock.elapsedRealtime())
                        ConnectionLog.add("PROBE","POOL_CONFIG","workers=$workerLimit")
                        repeat(workerLimit) { index ->
                            launch {
                                Probes.withWorker(getApplication(),index+1) {
                                while(true) {
                                    val checked=lastBudgetCheck.get();val currentTime=android.os.SystemClock.elapsedRealtime()
                                    if(currentTime-checked>=1000&&lastBudgetCheck.compareAndSet(checked,currentTime)) {
                                        val limit=capacity();val previousBudget=budget.getAndUpdate { minOf(it,limit) }
                                        if(limit<previousBudget)ConnectionLog.add("PROBE","POOL_BACKPRESSURE","workers=$limit")
                                    }
                                    if(index>=budget.get())break
                                    val server=queue.receiveCatching().getOrNull()?:break
                                    try {
                                        val samples=mutableListOf<Long>()
                                        var status="FAILED"
                                        repeat(options.attempts) { attempt ->
                                            suspend fun probe():ProbeMeasurement =
                                                try {
                                                    Probes.measureDetailed(getApplication(),listOf(server),options,worker=index+1)[server.id]
                                                        ?: ProbeMeasurement(null,"SERVICE_ERROR")
                                                } catch(e:TimeoutCancellationException) {
                                                    currentCoroutineContext().ensureActive()
                                                    ProbeMeasurement(null,"TIMEOUT")
                                                }
                                            var result=probe()
                                            if(result.status=="SERVICE_ERROR") { delay(250); result=probe() }
                                            status=result.status
                                            ConnectionLog.add("PROBE",options.mode.name,"server="+targets.indexOf(server)+" status="+status+" ms="+(result.delay?:-1L))
                                            ConnectionLog.add("PROBE","TIMINGS","server="+targets.indexOf(server)+" stage="+result.stage+" dns="+result.dnsMs+" tcp="+result.tcpMs+" core="+result.coreMs+" tls="+result.tlsMs+" https="+result.proxyMs)
                                            if(status=="OK")result.delay?.let(samples::add)
                                            if(attempt<options.attempts-1)delay(options.intervalMs.toLong())
                                        }
                                        val complete=samples.size==options.attempts
                                        if(status in setOf("SERVICE_ERROR","CORE_BUSY")) {
                                            val reduced=budget.updateAndGet { (it/2).coerceAtLeast(1) }
                                            ConnectionLog.add("PROBE","POOL_BACKPRESSURE","workers=$reduced")
                                        }
                                        repository.measurement(server.id,if(complete)samples.sorted()[samples.size/2]else null,
                                            options.mode.name,if(complete)"OK"else status.takeUnless{it=="OK"}?:"FAILED",fingerprints[server.id])
                                    } finally { _probingIds.update{it-server.id} }
                                }
                                }
                            }
                        }
                    }
                } else for(batch in allowed.chunked(options.parallelism)) {
                    _probingIds.value=batch.map{it.id}.toSet()
                    val samples=batch.associate{it.id to mutableListOf<Long>()};val statuses=mutableMapOf<String,String>()
                    repeat(options.attempts) { attempt->
                        var measured=Probes.measureDetailed(getApplication(),batch,options)
                        if(!BuildConfig.SIGNET_ACCOUNT&&measured.values.all{it.status=="SERVICE_ERROR"}){
                            // A dying isolated process can race the next bind. Retry transport once, not servers.
                            delay(250)
                            measured=Probes.measureDetailed(getApplication(),batch,options)
                        }
                        measured.forEach { (id,result)->
                            ConnectionLog.add("PROBE",options.mode.name,"server="+targets.indexOfFirst{it.id==id}+" status="+result.status+" ms="+(result.delay?:-1L))
                            result.delay?.let { samples.getValue(id).add(it) };statuses[id]=result.status
                        }
                        if(attempt<options.attempts-1)delay(options.intervalMs.toLong())
                    }
                    batch.forEach { server->val values=samples.getValue(server.id).sorted();val complete=if(BuildConfig.SIGNET_ACCOUNT)values.isNotEmpty()else values.size==options.attempts;repository.measurement(server.id,if(complete)values.getOrNull(values.size/2)else null,options.mode.name,if(complete)"OK"else statuses[server.id]?.takeUnless{it=="OK"}?:"FAILED",fingerprints[server.id]) }
                    _probingIds.value=emptySet()
                    delay(200)
                }
                // A probe NEVER changes the selection or the server's AUTO configuration.
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { repository.notify("Не удалось измерить задержку") }
            finally { _probingIds.value=emptySet();_probing.value = false;automaticProbe=false }
        }
    }
    fun diagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            val previous=ConnectionHealth.latest.value
            _diagnostic.value="Проверяем HTTPS-соединение…"
            try {
                val result=ConnectionHealth.check(state.value.settings.connectionCheckUrl,attempts=1,record=false,throughTunnel=vpn.value.phase==VpnPhase.CONNECTED)
                val transport=state.value.server?.let{com.signet.core.ServerDisplayModel.from(it).transport}?:"Не выбран"
                _diagnostic.value="Signet ${BuildConfig.VERSION_NAME}\nXray ${NativeCore.version()}\n\nVPN: ${vpn.value.phase}\nПрофиль: $transport\nРежим измерения: ${state.value.settings.probes.mode}\n\nПри подключении:\n${previous?.description?:"Проверка ещё не выполнялась"}\nПопыток: ${previous?.attempts?:0}\n\nСейчас:\n${result.description}\n\nПрофилей: ${state.value.subscriptions.size}\nСерверов: ${state.value.servers.size}\n\nАдреса серверов, ссылка подписки и ключи исключены."
            }catch(e:CancellationException){throw e}
            catch(e:Exception){_diagnostic.value="Не удалось выполнить диагностику. Код: ${ConnectionHealth.category(e)}"}
        }
    }
}
