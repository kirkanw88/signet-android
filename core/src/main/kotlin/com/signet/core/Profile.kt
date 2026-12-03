package com.signet.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

data class Server(
    val id: String, val name: String, val config: String, val outboundTag: String,
    val countryCode: String? = null, val city: String? = null,
    val latitude: Double? = null, val longitude: Double? = null,
    val latencyMs: Long? = null, val checkedAt: Long = 0, val available: Boolean? = null,
    val favorite: Boolean = false, val successes: Int = 0, val originalConfig: String = config,
    val isAuto: Boolean = false, val description: String? = null, val profileKey: String? = null,
    val enabled: Boolean = true, val probeMode: String? = null, val probeMessage:String?=null
) {
    val countryName: String get() = countryCode?.let { Locale("", it).getDisplayCountry(Locale("ru")) } ?: "Локация не указана"
}

object Profiles {
    private val separators=Regex("[^\\p{L}\\p{N}]+")
    private fun words(value:String)=value.lowercase(Locale.ROOT).replace(Regex("(?<=\\p{L})(?=\\d)")," ").replace(separators," ").trim()
    private val countryLabels by lazy {
        (Locale.getISOCountries().flatMap { code->listOf(code,Locale("",code).getDisplayCountry(Locale.ENGLISH),Locale("",code).getDisplayCountry(Locale("ru"))).map{words(it) to code} }+
            listOf("russia" to "RU","usa" to "US","uk" to "GB","uae" to "AE","south korea" to "KR"))
            .distinctBy{it.first}.sortedByDescending{it.first.length}
    }
    private fun countryFromName(name:String):String? {
        val text=" ${words(DisplayText.clean(name))} "
        return countryLabels.firstOrNull{(label,_)->text.contains(" $label ")}?.second
    }
    fun id(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    /** Full configurations remain opaque: do not project them through the share-link converter. */
    fun parseJson(text: String): List<Server> {
        val trimmed = text.trim()
        val items = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray().put(JSONObject(trimmed))
        require(items.length() in 1..500) { "Некорректное количество конфигураций" }
        return (0 until items.length()).map { index ->
            val config = items.getJSONObject(index)
            val outbounds = config.optJSONArray("outbounds") ?: error("Нет outbounds")
            require(outbounds.length() > 0) { "Нет исходящих подключений" }
            val first = (0 until outbounds.length()).map { outbounds.getJSONObject(it) }.firstOrNull {
                it.optString("protocol") !in listOf("freedom", "blackhole", "dns", "loopback")
            } ?: outbounds.getJSONObject(0)
            val tag = first.optString("tag", "")
            val name = config.optString("remarks").ifBlank { first.optString("tag").ifBlank { "Профиль ${index + 1}" } }
            val meta = config.optJSONObject("signet") ?: first.optJSONObject("signet")
            val country = meta?.optString("countryCode")?.takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase()
                ?: flagCountry(name) ?: countryFromName(name)
            val isAuto = meta?.optString("selectionMode") == "auto" || name.trim().equals("AUTO", ignoreCase = true) || Regex("(?i)signet[ _-]+auto(?:\\b|$)").containsMatchIn(name)
            Server(id(config.toString()), name, config.toString(), tag, if(isAuto) null else country,
                meta?.optString("city")?.takeIf { it.isNotBlank() },
                meta?.let { if (it.has("latitude")) it.getDouble("latitude") else null },
                meta?.let { if (it.has("longitude")) it.getDouble("longitude") else null },
                isAuto = isAuto, description = (meta?.optString("description")?.takeIf { it.isNotBlank() } ?: config.optJSONObject("meta")?.optString("serverDescription")?.takeIf { it.isNotBlank() }),
                profileKey = meta?.optString("profileId")?.takeIf { it.isNotBlank() }, enabled = meta?.optBoolean("enabled", true) ?: true)
        }
    }

    fun flagCountry(name: String): String? {
        val codes = name.codePoints().toArray()
        for (i in 0 until codes.size - 1) if (codes[i] in 0x1F1E6..0x1F1FF && codes[i + 1] in 0x1F1E6..0x1F1FF)
            return "${(codes[i] - 0x1F1E6 + 65).toChar()}${(codes[i + 1] - 0x1F1E6 + 65).toChar()}"
        return Regex("(?:^|[ |_/\\-])([A-Z]{2})(?:$|[ |_/\\-])").find(name)?.groupValues?.get(1)?.takeIf { it in Locale.getISOCountries() }
    }

    fun decode(text: String): String {
        val raw = text.trim().removePrefix("\uFEFF")
        if (raw.startsWith("{") || raw.startsWith("[") || raw.contains("://")) return raw
        return runCatching { String(Base64.getMimeDecoder().decode(raw), Charsets.UTF_8).trim() }.getOrDefault(raw)
    }

    fun userInfo(header: String?): Map<String, Long> = header.orEmpty().split(';').mapNotNull {
        val p = it.trim().split('=', limit = 2)
        if (p.size == 2) p[1].toLongOrNull()?.takeIf{it>=0}?.let { value -> p[0] to value } else null
    }.toMap()

    /** AUTO is a delivered profile. No generated AUTO, scoring, fallback, or local balancing. */
    fun auto(servers: List<Server>): Server? = servers.firstOrNull { it.isAuto && it.enabled }

    fun androidRuntime(server:Server,fd:Int,metricsPort:Int,assets:String,dns:String):JSONObject {
        val config=runtime(server,fd,metricsPort,assets,dns)
        // runtime() supplies a legacy default; Android uses TCP DNS for profiles without a DNS section.
        if(!JSONObject(server.config).has("dns"))config.remove("dns")
        return AndroidDns.adapt(config,dns)
    }

    fun runtime(server: Server, fd: Int, metricsPort: Int, assets: String, dns: String): JSONObject {
        val config = JSONObject(server.config)
        val env = config.optJSONObject("env") ?: JSONObject()
        // Preserve ALL outbound objects and their order, including untagged server-provided AUTO.
        env.put("xray.tun.fd", fd.toString()).put("xray.location.asset", assets)
        config.put("env", env)
        // Imported external listeners are not exposed. Routing, DNS, transport and opaque fields remain untouched.
        val inbounds = JSONArray()
        val originalTag = TemplateCompatibility.inboundTag(config)
        val sniffing=TemplateCompatibility.sourceInbound(config)?.optJSONObject("sniffing")
        inbounds.put(JSONObject().put("tag", originalTag).put("protocol", "tun").put("settings", JSONObject().put("name", "signet").put("MTU", 1500)))
        config.put("inbounds", inbounds)
        if(sniffing!=null)inbounds.getJSONObject(0).put("sniffing",JSONObject(sniffing.toString()))
        if (!config.has("dns")) config.put("dns", JSONObject().put("servers", JSONArray().put(dns)))
        config.put("log", JSONObject().put("loglevel", "none"))
        config.put("metrics", JSONObject().put("tag", "signet-metrics").put("listen", "127.0.0.1:$metricsPort"))
        val stats = config.optJSONObject("stats") ?: JSONObject(); config.put("stats", stats)
        val policy = config.optJSONObject("policy") ?: JSONObject()
        val system = policy.optJSONObject("system") ?: JSONObject()
        system.put("statsOutboundUplink", true).put("statsOutboundDownlink", true).put("statsInboundUplink",true).put("statsInboundDownlink",true)
        policy.put("system", system); config.put("policy", policy)
        return config
    }
    /** Local mixed proxy, preserving the original inbound tag for routing and AUTO. */
    fun proxyRuntime(server:Server,port:Int,metricsPort:Int,assets:String,dns:String,user:String,password:String):JSONObject {
        require(port in 1024..65535 && metricsPort in 1024..65535 && port!=metricsPort)
        require(user.isNotBlank() && password.isNotBlank())
        // Do not inject virtual-device DNS rules into a session without a TUN.
        val config=runtime(server,0,metricsPort,assets,dns)
        config.getJSONObject("env").remove("xray.tun.fd")
        val inbound=config.getJSONArray("inbounds").getJSONObject(0)
        inbound.put("protocol","mixed").put("listen","127.0.0.1").put("port",port)
            .put("settings",JSONObject().put("auth","password").put("accounts",JSONArray().put(JSONObject().put("user",user).put("pass",password))).put("udp",true))
        config.remove("api")
        return config
    }

    fun probeRuntime(server:Server,port:Int,assets:String,secret:String,strict:Boolean=false):JSONObject {
        val config=JSONObject(server.config)
        val tag=TemplateCompatibility.inboundTag(config)
        val sniffing=TemplateCompatibility.sourceInbound(config)?.optJSONObject("sniffing")
        config.put("inbounds",JSONArray().put(JSONObject().put("tag",tag).put("listen","127.0.0.1").put("port",port).put("protocol","http").put("settings",JSONObject().put("accounts",JSONArray().put(JSONObject().put("user","signet").put("pass",secret))))))
        if(sniffing!=null)config.getJSONArray("inbounds").getJSONObject(0).put("sniffing",JSONObject(sniffing.toString()))
        val env=config.optJSONObject("env")?:JSONObject();env.remove("xray.tun.fd");env.put("xray.location.asset",assets);config.put("env",env)
        config.remove("metrics");config.remove("api");config.put("log",JSONObject().put("loglevel","none"))
        val out=config.getJSONArray("outbounds")
        val carriers=(0 until out.length()).map(out::getJSONObject).filter {
            it.optString("protocol") !in setOf("freedom","blackhole","dns","loopback")
        }
        val hasBalancer=(config.optJSONObject("routing")?.optJSONArray("balancers")?.length() ?: 0)>0
        require(!strict||carriers.isNotEmpty()) { "No proxy outbound for probe" }
        if(strict&&!server.isAuto&&!hasBalancer&&carriers.size==1){
            // A single carrier is the selected node. Composite templates must
            // retain the provider's rules and may not start at the first outbound.
            val target=carriers.single()
            var targetTag=target.optString("tag")
            if(targetTag.isBlank()){
                targetTag="signet-probe-target"
                while((0 until out.length()).any{out.getJSONObject(it).optString("tag")==targetTag})targetTag+="-"
                target.put("tag",targetTag)
            }
            val routing=config.optJSONObject("routing")?:JSONObject()
            val rules=JSONArray().put(JSONObject().put("type","field").put("inboundTag",JSONArray().put(tag)).put("outboundTag",targetTag))
            routing.optJSONArray("rules")?.let{old->for(i in 0 until old.length())rules.put(old.get(i))}
            config.put("routing",routing.put("rules",rules))
        }
        return config
    }
}
