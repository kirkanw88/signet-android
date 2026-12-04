package com.signet.client.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import com.signet.core.ProbeSettings
import com.signet.core.ProbeMode
import com.signet.core.UniversalDefaults
import com.signet.core.SignetLinks

val Context.settingsStore by preferencesDataStore("signet_settings")
data class Settings(
    val reconnect: Boolean = true, val autoConnect: Boolean = false, val dns: String = "1.1.1.1",
    val graphics: String = if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)"Balanced"else com.signet.core.UniversalDefaults.GRAPHICS, val reduceMotion: Boolean = false,
    val appMode: String = "all", val packages: Set<String> = emptySet(), val cabinet: String = if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)SignetLinks.CABINET else "",
    val hwid: Boolean = true, val probes:ProbeSettings=defaultProbeSettings(),val automaticUpdates:Boolean=true,
    val connectionCheckUrl:String=if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)"https://example.com"else com.signet.core.UniversalDefaults.CONNECTION_URL,val logging:Boolean=true,val theme:String="dark",val collapsedSubscriptions:Set<String> = emptySet(),val pinnedSubscriptions:Set<String> = emptySet(),val showTrafficRates:Boolean=true,val preferRustCore:Boolean=false,val routingPreset:String="subscription",val connectOnBoot:Boolean=false,val geoAutoUpdate:Boolean=false,val proxyOnly:Boolean=false,val proxyPort:Int=10808,
    val neededAppsIncluded: Set<String> = emptySet(), val neededAppsExcluded: Set<String> = emptySet()
)
private fun defaultProbeSettings(): ProbeSettings =
    if (com.signet.client.BuildConfig.SIGNET_ACCOUNT) ProbeSettings()
    else ProbeSettings(mode = ProbeMode.XRAY, url = UniversalDefaults.CONNECTION_URL, timeoutMs = 6000)

internal fun Settings.effectiveProbes(): ProbeSettings =
    if (!com.signet.client.BuildConfig.SIGNET_ACCOUNT && probes.mode == ProbeMode.HTTPS)
        probes.copy(mode = ProbeMode.XRAY)
    else probes

class SettingsStore(private val context: Context) {
    suspend fun load(): Settings {
        if(!com.signet.client.BuildConfig.SIGNET_ACCOUNT)context.settingsStore.edit{p->
            val migration=booleanPreferencesKey("health_default_0210")
            if(p[migration]!=true){
                val key=stringPreferencesKey("connectionCheckUrl")
                if(p[key]==null||p[key]?.trimEnd('/')=="https://example.com")p[key]=com.signet.core.UniversalDefaults.CONNECTION_URL
                p[migration]=true
            }
            val simplified=booleanPreferencesKey("universal_vpn_only_v1")
            if(p[simplified]!=true){
                val proxy=booleanPreferencesKey("proxyOnly")
                if(p[proxy]==true){
                    p.remove(proxy)
                    // Consent for a local proxy does not authorize an automatic VPN.
                    p[booleanPreferencesKey("autoConnect")]=false
                    p[booleanPreferencesKey("connectOnBoot")]=false
                }
                p[simplified]=true
            }
        }
        val p = context.settingsStore.data.first()
        return Settings(p[booleanPreferencesKey("reconnect")] ?: true, p[booleanPreferencesKey("autoConnect")] ?: false,
            p[stringPreferencesKey("dns")] ?: "1.1.1.1", if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)p[stringPreferencesKey("graphics")] ?: "Balanced"else com.signet.core.UniversalDefaults.GRAPHICS,
            if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)p[booleanPreferencesKey("reduceMotion")] ?: false else false, p[stringPreferencesKey("appMode")] ?: "all",
            p[stringSetPreferencesKey("packages")] ?: emptySet(), if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)SignetLinks.CABINET else "", true,
            p[stringPreferencesKey("probes")]?.let { runCatching { ProbeSettings.parse(it) }.getOrNull() }?:defaultProbeSettings(),if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)p[booleanPreferencesKey("automaticUpdates")]?:true else true,
            p[stringPreferencesKey("connectionCheckUrl")]?.takeIf{com.signet.core.SubscriptionMetadata.safeLink(it)!=null}?:(if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)"https://example.com"else com.signet.core.UniversalDefaults.CONNECTION_URL),true,p[stringPreferencesKey("theme")]?.takeIf{it in setOf("dark","light","system")}?:"dark",p[stringSetPreferencesKey("collapsedSubscriptions")]?:emptySet(),p[stringSetPreferencesKey("pinnedSubscriptions")]?:emptySet(),p[booleanPreferencesKey("showTrafficRates")]?:true,p[booleanPreferencesKey("preferRustCore")]?:false,p[stringPreferencesKey("routingPreset")]?.takeIf{it in setOf("subscription","custom","needed","except_ru","all")}?: "subscription",p[booleanPreferencesKey("connectOnBoot")]?:false,p[booleanPreferencesKey("geoAutoUpdate")]?:false,p[booleanPreferencesKey("proxyOnly")]?:false,p[intPreferencesKey("proxyPort")]?.takeIf{it in 1024..65535}?:10808,
            p[stringSetPreferencesKey("neededAppsIncluded")].orEmpty(),
            p[stringSetPreferencesKey("neededAppsExcluded")].orEmpty())
    }
    suspend fun save(s: Settings) = context.settingsStore.edit {
        it[booleanPreferencesKey("reconnect")] = s.reconnect; it[booleanPreferencesKey("autoConnect")] = s.autoConnect
        it[stringPreferencesKey("dns")] = s.dns; it[stringPreferencesKey("graphics")] = if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)s.graphics else com.signet.core.UniversalDefaults.GRAPHICS
        it[booleanPreferencesKey("reduceMotion")] = com.signet.client.BuildConfig.SIGNET_ACCOUNT&&s.reduceMotion; it[stringPreferencesKey("appMode")] = s.appMode
        it[stringSetPreferencesKey("packages")] = s.packages; it[stringPreferencesKey("cabinet")] = if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)SignetLinks.CABINET else ""
        it[booleanPreferencesKey("hwid")] = true
        require(com.signet.core.SubscriptionMetadata.safeLink(s.connectionCheckUrl)!=null)
        it[stringPreferencesKey("connectionCheckUrl")] = s.connectionCheckUrl
        it[stringPreferencesKey("probes")] = s.probes.validated().json().toString()
        it[booleanPreferencesKey("automaticUpdates")] = if(com.signet.client.BuildConfig.SIGNET_ACCOUNT)s.automaticUpdates else true
        it.remove(booleanPreferencesKey("logging"))
        require(s.theme in setOf("dark","light","system"))
        it[stringPreferencesKey("theme")] = s.theme
        it[stringSetPreferencesKey("collapsedSubscriptions")] = s.collapsedSubscriptions
        it[stringSetPreferencesKey("pinnedSubscriptions")] = s.pinnedSubscriptions
        it[booleanPreferencesKey("showTrafficRates")] = s.showTrafficRates
        it[booleanPreferencesKey("preferRustCore")] = s.preferRustCore
        it[stringPreferencesKey("routingPreset")] = s.routingPreset
        it[booleanPreferencesKey("connectOnBoot")] = s.connectOnBoot
        it[booleanPreferencesKey("geoAutoUpdate")] = s.geoAutoUpdate
        require(s.proxyPort in 1024..65535)
        it[booleanPreferencesKey("proxyOnly")] = s.proxyOnly
        it[intPreferencesKey("proxyPort")] = s.proxyPort
        it[stringSetPreferencesKey("neededAppsIncluded")] = s.neededAppsIncluded
        it[stringSetPreferencesKey("neededAppsExcluded")] = s.neededAppsExcluded
    }
}
