package com.signet.client.data

import android.content.Context
import android.os.Build
import com.signet.client.vpn.NativeCore
import com.signet.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.*
import java.util.UUID
import java.util.concurrent.TimeUnit

data class Subscription(val id: String, val title: String, val url: String?, val servers: List<Server>, val info: Map<String, Long> = emptyMap(), val updated: Long = System.currentTimeMillis(), val ageKey: String = "", val metadata:SubscriptionMetadata=SubscriptionMetadata(),val format:String="XRAY_JSON",val error:String?=null,val oauthConsent:Boolean=false)
data class AppState(val subscriptions: List<Subscription> = emptyList(), val selected: String? = null, val settings: Settings = Settings(), val busy: Boolean = false, val message: String? = null, val ready: Boolean = false) {
    val servers get() = subscriptions.flatMap { it.servers }
    val server get() = servers.firstOrNull { it.id == selected }
}
class Repository(private val context: Context, private val vault: Vault, private val settingsStore: SettingsStore) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val importMutex=Mutex()
    private var unlocked=false
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(45,TimeUnit.SECONDS).followRedirects(false).build()
    private var installId = UUID.randomUUID().toString()
    // Small cache separate from the encrypted subscription vault, with no raw profile or URL.
    private val probeCache = context.getSharedPreferences("probe_cache_v1", Context.MODE_PRIVATE)
    private val probeFingerprints = java.util.concurrent.ConcurrentHashMap<String,String>()
    private var probeSave: Job? = null
    fun probeFingerprint(server:Server, settings:Settings=state.value.settings,network:String=com.signet.client.vpn.NetworkIdentity.current(context)):String =
        com.signet.client.vpn.ProbeFreshness.fingerprint(server.config,
            settings.probes.json().toString()+"|"+settings.dns+"|"+settings.preferRustCore+"|"+settings.routingPreset,
            network)
    fun freshProbe(server:Server, now:Long,settings:Settings=state.value.settings,network:String=com.signet.client.vpn.NetworkIdentity.current(context)):Boolean =
        com.signet.client.vpn.ProbeFreshness.isFresh(server.checkedAt,now,server.available==true&&server.latencyMs!=null,
            probeFingerprints[server.id]==probeFingerprint(server,settings,network))
    private fun probeKey(server:Server):String {
        val hash=java.security.MessageDigest.getInstance("SHA-256")
        return hash.digest((server.id+"\u0000"+server.config).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun restoreProbe(server:Server, settings:Settings,network:String):Server {
        return runCatching {
            val entry=JSONObject(probeCache.getString(probeKey(server),null)?:return server)
            val checked=entry.getLong("checked")
            val latency=entry.getLong("latency")
            val mode=settings.probes.mode.name
            if(latency<0 || !com.signet.client.vpn.ProbeFreshness.isFresh(checked,System.currentTimeMillis(),true,entry.getString("mode")==mode) ||
                entry.optString("fingerprint")!=probeFingerprint(server,settings,network)) server
            else {
                probeFingerprints[server.id]=entry.getString("fingerprint")
                server.copy(latencyMs=latency,available=true,checkedAt=checked,probeMode=mode,probeMessage="OK")
            }
        }.getOrDefault(server)
    }
    private fun saveProbeCache(next:AppState) {
        val now=System.currentTimeMillis()
        val network=com.signet.client.vpn.NetworkIdentity.current(context)
        val editor=probeCache.edit().clear()
        next.servers.filter { freshProbe(it,now,next.settings,network) }.take(500).forEach {
            editor.putString(probeKey(it),JSONObject().put("checked",it.checkedAt).put("latency",it.latencyMs).put("mode",it.probeMode).put("fingerprint",probeFingerprints[it.id]).toString())
        }
        editor.apply()
    }
    init { scope.launch {
        runCatching {
            ConnectionLog.initialize(context)
            val settings = settingsStore.load()
            ConnectionLog.configure(settings.logging)
            val saved = vault.read()?.let(::JSONObject)
            installId = saved?.optString("installation")?.takeIf { it.isNotBlank() } ?: installId
            val subs = saved?.optJSONArray("subscriptions") ?: JSONArray()
            val loaded = (0 until subs.length()).map { i ->
                val o = subs.getJSONObject(i); val a = o.getJSONArray("servers")
                Subscription(o.getString("id"), o.getString("title"), o.optString("url").takeIf { it.isNotBlank() },
                    (0 until a.length()).map { j ->
                        val s = a.getJSONObject(j); Profiles.parseJson(s.getString("config")).first().copy(
                            id = s.getString("id"), favorite = s.optBoolean("favorite"), successes = s.optInt("successes"), originalConfig = s.optString("original").takeIf { it.isNotEmpty() } ?: s.getString("config"))
                    }, Profiles.userInfo(o.optString("info")), o.optLong("updated"),o.optString("ageKey"),o.optJSONObject("metadata")?.let(SubscriptionMetadata::parse)?:SubscriptionMetadata(),o.optString("format","XRAY_JSON"),oauthConsent=o.optBoolean("oauthConsent"))
            }
            val network=com.signet.client.vpn.NetworkIdentity.current(context)
            val selected=saved?.optString("selected")?.takeIf { id -> id.isNotBlank()&&loaded.any { sub -> sub.servers.any { it.id==id&&it.enabled } } }
            _state.value = AppState(loaded.map { sub -> sub.copy(servers=sub.servers.map { restoreProbe(it,settings,network) }) }, selected, settings)
            unlocked=true
            if(saved==null) persist()
            _state.update { it.copy(ready=true) }
        }.onFailure { _state.update { it.copy(ready = true, message = "Не удалось прочитать защищённое хранилище. Данные не перезаписаны.") } }
    } }
    suspend fun awaitReady() = state.first { it.ready }
    private suspend fun persist(s:AppState=state.value) {
        check(unlocked) { "Защищённое хранилище недоступно" }
        val subs = JSONArray()
        s.subscriptions.forEach { sub ->
            val servers = JSONArray(); sub.servers.forEach { servers.put(JSONObject().put("id", it.id).put("config", it.config).put("original", if(it.config!=it.originalConfig)it.originalConfig else "").put("favorite", it.favorite).put("successes", it.successes)) }
            subs.put(JSONObject().put("id", sub.id).put("title", sub.title).put("url", sub.url ?: "").put("updated", sub.updated)
                .put("info", sub.info.entries.joinToString(";") { "${it.key}=${it.value}" }).put("servers", servers).put("ageKey",sub.ageKey).put("metadata",sub.metadata.json()).put("format",sub.format).put("oauthConsent",sub.oauthConsent))
        }
        vault.write(JSONObject().put("installation", installId).put("selected", s.selected).put("subscriptions", subs).toString())
    }
    private suspend fun commit(next:AppState){persist(next);_state.value=next; saveProbeCache(next)}
    fun allowsOAuth(serverId:String):Boolean=state.value.subscriptions.any{it.oauthConsent&&it.servers.any{s->s.id==serverId}}
    fun clearMessage() = _state.update { it.copy(message = null) }
    fun notify(text: String) = _state.update { it.copy(message = text) }
    suspend fun select(id: String) = mutex.withLock {
        require(state.value.servers.any { it.id == id && it.enabled }) { "Профиль недоступен" }
        commit(state.value.copy(selected=id))
    }
    suspend fun settings(s: Settings) = mutex.withLock { val fixed=s.copy(reduceMotion=com.signet.client.BuildConfig.SIGNET_ACCOUNT&&s.reduceMotion,pinnedSubscriptions=state.value.settings.pinnedSubscriptions,collapsedSubscriptions=state.value.settings.collapsedSubscriptions,graphics=if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)s.graphics else UniversalDefaults.GRAPHICS,automaticUpdates=if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)s.automaticUpdates else true,cabinet=if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)SignetLinks.CABINET else "",hwid=true);settingsStore.save(fixed);ConnectionLog.configure(fixed.logging); _state.update { it.copy(settings = fixed) } }
    suspend fun reset(full: Boolean) {
        awaitReady()
        importMutex.withLock { mutex.withLock {
            check(unlocked)
            com.signet.client.vpn.AutomationAccess.disable(context)
            val current = state.value
            val defaults = Settings()
            val subscriptions = if (full) emptyList() else current.subscriptions.map { sub ->
                sub.copy(servers = sub.servers.map { it.copy(latencyMs=null, available=null, checkedAt=0L, probeMessage=null) })
            }
            settingsStore.save(defaults)
            commit(current.copy(settings=defaults, subscriptions=subscriptions, selected=if(full)null else current.selected, message="Настройки сброшены"))
            probeCache.edit().clear().apply()
            if(full) ConnectionLog.clear()
            ConnectionLog.add("APP", if(full)"RESET_FULL" else "RESET_PARTIAL")
        } }
    }
    suspend fun favorite(id: String) = updateServers { if (it.id == id) it.copy(favorite = !it.favorite) else it }
    suspend fun success(id: String) = updateServers { if (it.id == id) it.copy(successes = it.successes + 1) else it }
    suspend fun edit(id: String, text: String) {
        require(text.length <= 512 * 1024) { "Профиль слишком большой для редактора" }
        val parsed = Profiles.parseJson(text).single()
        require(state.value.servers.firstOrNull { it.id==id }?.isAuto != true) { "AUTO управляется сервером" }
        updateServers { if(it.id==id) parsed.copy(id=id,favorite=it.favorite,successes=it.successes,originalConfig=it.originalConfig) else it }
    }
    suspend fun restore(id: String) = updateServers { if(it.id==id) it.copy(config=it.originalConfig) else it }
    private suspend fun updateServers(persistent: Boolean = true, f: (Server) -> Server) = mutex.withLock {
        val next=state.value.copy(subscriptions=state.value.subscriptions.map{sub->sub.copy(servers=sub.servers.map(f))})
        if(persistent)commit(next)else {
            _state.value=next
            // Hundreds of measurements share one bounded disk write, not one full cache rewrite per row.
            if(probeSave?.isActive!=true)probeSave=scope.launch { delay(500);mutex.withLock { saveProbeCache(state.value) } }
        }
    }
    suspend fun toggleSubscription(id:String)=mutex.withLock {
        val current=state.value
        val collapsed=SubscriptionGroups.toggle(current.settings.collapsedSubscriptions,id,current.subscriptions.map{it.id}.toSet())
        val settings=current.settings.copy(collapsedSubscriptions=collapsed)
        settingsStore.save(settings);_state.update{it.copy(settings=settings)}
    }
    suspend fun pinSubscription(id:String)=mutex.withLock {
        val current=state.value
        val pinned=SubscriptionGroups.toggle(current.settings.pinnedSubscriptions,id,current.subscriptions.map{it.id}.toSet())
        val settings=current.settings.copy(pinnedSubscriptions=pinned)
        settingsStore.save(settings);_state.update{it.copy(settings=settings)}
    }
    suspend fun refreshSubscription(id:String){awaitReady();state.value.subscriptions.firstOrNull{it.id==id}?.url?.let{import(it,id)}}
    suspend fun remove(id: String) = mutex.withLock {
        val s=state.value;val subs=s.subscriptions.filterNot{it.id==id}
        val settings=s.settings.copy(pinnedSubscriptions=s.settings.pinnedSubscriptions.intersect(subs.map{it.id}.toSet()),collapsedSubscriptions=s.settings.collapsedSubscriptions.intersect(subs.map{it.id}.toSet()))
        settingsStore.save(settings)
        commit(s.copy(subscriptions=subs,settings=settings,selected=s.selected?.takeIf{selected->subs.any{sub->sub.servers.any{it.id==selected}}}))
    }
    suspend fun import(input: String, existingId: String? = null, ageKey: String = "",allowXDriveOAuth:Boolean=false) = withContext(Dispatchers.IO) { importMutex.withLock {
        awaitReady(); _state.update { it.copy(busy = true) }
        try {
            check(unlocked) { "Хранилище недоступно" }
            require(input.toByteArray().size <= 4*1024*1024) { "Слишком большой импорт" }
            var text = input.trim(); var url: String? = null; var title = "Подписка"; var info = emptyMap<String, Long>();var metadata=SubscriptionMetadata()
            if (text.startsWith("https://")) {
                require(SubscriptionMetadata.safeLink(text)!=null) { "Неверная HTTPS ссылка" }
                url = text
                if(!com.signet.client.BuildConfig.SIGNET_ACCOUNT){
                    val result=SubscriptionDownload.fetch(client,text,"SignetVPN/${com.signet.client.BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})",
                        mapOf("X-Hwid" to installId,"X-Device-Os" to "Android","X-Ver-Os" to Build.VERSION.RELEASE,"X-Device-Model" to Build.MODEL)) { code->ConnectionLog.add("SUBSCRIPTION",code) }
                    text=result.text
                    title=SubscriptionMetadata.text(result.headers["profile-title"],200).ifBlank{"Подписка"}
                    metadata=SubscriptionMetadata.headers{name->result.headers[name]}
                    info=Profiles.userInfo(result.headers["subscription-userinfo"])
                } else {
                    var next = SubscriptionRequest.jsonUrl(text)
                    var fallbackAvailable=next!=text
                    var fetched = false
                    repeat(6) {
                        if (fetched) return@repeat
                        require(SubscriptionMetadata.safeLink(next)!=null) { "Разрешены только корректные HTTPS ссылки без встроенных учётных данных" }
                        val request = Request.Builder().url(next).header("User-Agent", "SignetVPN/${com.signet.client.BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})").header("Accept", "application/json, text/plain")
                        if (java.net.URI(next).host.equals(java.net.URI(url).host,true)) {
                            request.header("X-Hwid", installId).header("X-Device-Os", "Android").header("X-Ver-Os", Build.VERSION.RELEASE).header("X-Device-Model", Build.MODEL)
                        }
                        client.newCall(request.build()).awaitResponse().use { response ->
                            if(response.code in listOf(404,405)&&fallbackAvailable){
                                next=url!!;fallbackAvailable=false;ConnectionLog.add("SUBSCRIPTION","JSON_PATH_UNAVAILABLE")
                            } else if (response.code in 300..399) {
                                next = response.request.url.resolve(response.header("Location") ?: error("Нет адреса перенаправления"))?.toString() ?: error("Неверный адрес")
                            } else {
                                require(response.isSuccessful) { when(response.code){401->"Нужна действующая подписка или новая ссылка доступа";403->"Доступ запрещён. Проверьте статус подписки и лимит устройств";429->"Слишком много запросов. Повторите позже";else->"Не удалось получить подписку: HTTP ${response.code}"} }
                                val body = response.body ?: error("Пустой ответ")
                                require(body.contentLength() <= 4 * 1024 * 1024) { "Подписка слишком большая" }
                                val bytes = body.byteStream().readLimited(4 * 1024 * 1024)
                                require(bytes.size <= 4 * 1024 * 1024) { "Подписка слишком большая" }
                                text = String(bytes, Charsets.UTF_8)
                                title = SubscriptionMetadata.text(response.header("profile-title"),200).ifBlank{"Подписка"}
                                metadata=SubscriptionMetadata.headers { name->response.header(name) }
                                info = Profiles.userInfo(response.header("subscription-userinfo")); fetched = true
                            }
                        }
                    }
                    check(fetched) { "Слишком много перенаправлений" }
                }
            } else require(!text.startsWith("http://")) { "Нужна защищённая HTTPS ссылка" }
            text = Profiles.decode(text)
            val secret=ageKey.ifEmpty { state.value.subscriptions.firstOrNull { it.id==existingId }?.ageKey.orEmpty() }
            if(text.startsWith("-----BEGIN AGE ENCRYPTED FILE-----")) {
                require(secret.isNotBlank()) { "Требуется ключ AGE" }
                text=Profiles.decode(NativeCore.call("decodeSubscriptionText",JSONObject().put("text",text).put("age",JSONObject().put("secretKey",secret))).getString("text"))
            }
            val isJson=text.startsWith("{")||text.startsWith("[")
            ConnectionLog.add("SUBSCRIPTION","FORMAT",if(isJson)"JSON"else"URI")
            val subId = existingId ?: Profiles.id(url ?: text)
            val previous = state.value.subscriptions.firstOrNull { it.id == subId }
            if(url!=null&&previous?.format=="XRAY_JSON"&&!isJson){
                ConnectionLog.add("SUBSCRIPTION","JSON_DOWNGRADE_REJECTED")
                val warning="Сервис временно не отдал полный JSON. Предыдущая конфигурация сохранена."
                if(!com.signet.client.BuildConfig.SIGNET_ACCOUNT){
                    _state.update { current->current.copy(subscriptions=current.subscriptions.map { sub->
                        if(sub.id==subId)sub.copy(error=warning)else sub
                    }) }
                }
                notify(warning)
                return@withLock
            }
            val parsed = if (isJson) Profiles.parseJson(text) else {
                val nodes = NativeCore.call("convertShareLinksToXrayJson", JSONObject().put("text", text)).getJSONArray("outbounds")
                (0 until nodes.length()).flatMap { Profiles.parseJson(JSONObject().put("outbounds", JSONArray().put(nodes.getJSONObject(it))).toString()) }
            }
            val oauthConsent=allowXDriveOAuth || state.value.subscriptions.firstOrNull{it.id==existingId}?.oauthConsent==true
            require(oauthConsent || parsed.none{TransportChecks.requiresOAuthConsent(JSONObject(it.config))}) { "Для OAuth backend XDrive нужно отдельное согласие при импорте" }
            require(parsed.all{TemplateCompatibility.inspect(JSONObject(it.config)).accepted}) { "Шаблон не применим: нужен сформированный Xray JSON подписки без ошибок связей" }
            require(parsed.isNotEmpty()) { "В подписке нет серверов" }
            val servers = ProfileRefresh.reconcile(subId,previous?.servers.orEmpty(),parsed)
            mutex.withLock {
                require(existingId==null || state.value.subscriptions.any{it.id==existingId}) { "Подписка была удалена" }
                val others = state.value.subscriptions.filterNot { it.id == subId }
                require(others.size < 8 && others.sumOf { it.servers.size } + servers.size <= 500) { "Достигнут лимит профилей" }
                require(others.flatMap { it.servers }.sumOf { it.config.length } + servers.sumOf { it.config.length } <= 8 * 1024 * 1024) { "Достигнут лимит хранилища" }
                val sub = Subscription(subId, if (url == null) servers.first().name else title, url, servers, info,ageKey=secret,metadata=metadata,format=if(isJson)"XRAY_JSON"else"SHARE_LINKS",oauthConsent=oauthConsent)
                commit(state.value.copy(subscriptions = SubscriptionGroups.upsert(state.value.subscriptions,sub){it.id}, selected = ProfileRefresh.selection(state.value.selected,others.flatMap { s->s.servers }+servers,existingId==null), message = "Добавлено серверов: ${servers.size}"))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val safeMessage=if(!com.signet.client.BuildConfig.SIGNET_ACCOUNT)when(e.message){
                "HTTP 401"->"Требуется новая ссылка подписки или авторизация у провайдера."
                "HTTP 403"->"Провайдер отказал в доступе. Проверьте срок подписки и лимит устройств."
                "HTTP 429"->"Слишком много запросов. Повторите обновление позже."
                else->"Не удалось обновить подписку. Проверьте соединение и формат ответа."
            } else if(e.message?.startsWith("HTTP ")==true) e.message!! else "Не удалось импортировать профиль. Проверьте ссылку и формат конфигурации."
            if(existingId!=null){
                _state.update { current->current.copy(subscriptions=current.subscriptions.map { sub->if(sub.id==existingId)sub.copy(error=safeMessage)else sub }) }
            }
            notify(safeMessage)
        }
        finally { _state.update { it.copy(busy = false) } }
    } }
    suspend fun refreshAll(onlyDue:Boolean=false) { awaitReady(); state.value.subscriptions.filter { it.url != null && (!onlyDue || if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)System.currentTimeMillis()-it.updated>=it.metadata.updateHours*3_600_000L else UniversalDefaults.subscriptionDue(it.updated,System.currentTimeMillis())) }.forEach { import(it.url!!, it.id) } }
    suspend fun measurement(id: String, delay: Long?,mode:String="OUTBOUND",status:String?=null,fingerprint:String?=null) {
        updateServers(persistent = false) {
            if(it.id!=id)it else {
                probeFingerprints[id]=fingerprint?:probeFingerprint(it)
                it.copy(latencyMs=delay, available=if(status in setOf("UNSUPPORTED","CONSENT_REQUIRED")||
                    (!com.signet.client.BuildConfig.SIGNET_ACCOUNT&&status in setOf("NO_NETWORK","SERVICE_ERROR","PROBE_ERROR","DNS","TLS","IO","FAILED","CONFIG_ERROR","CORE_ERROR","CORE_BUSY","ASSET_ERROR","DNS_SETUP_ERROR","HTTP_ERROR")))null else delay!=null,
                    checkedAt=System.currentTimeMillis(),probeMode=mode,probeMessage=status)
            }
        }
    }
}
