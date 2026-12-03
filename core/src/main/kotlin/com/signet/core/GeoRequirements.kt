package com.signet.core

import org.json.JSONArray
import org.json.JSONObject

data class GeoRequirements(val domains:Set<String>,val ips:Set<String>) {
    companion object {
        fun collect(configs:Sequence<String>):GeoRequirements {
            val domains=linkedSetOf("geosite:private");val ips=linkedSetOf("geoip:private")
            fun walk(value:Any?) {
                when(value) {
                    is JSONObject -> value.keys().forEach { walk(value.opt(it)) }
                    is JSONArray -> (0 until value.length()).forEach { walk(value.opt(it)) }
                    is String -> {
                        if(value.startsWith("geosite:"))domains.add(value)
                        if(value.startsWith("geoip:"))ips.add(value)
                        require(domains.size+ips.size<=256&&value.length<=8192) { "GEO_REFERENCE_LIMIT" }
                    }
                }
            }
            configs.forEach { raw ->
                val config=JSONObject(raw)
                walk(config.optJSONObject("routing"));walk(config.optJSONObject("dns"))
            }
            require((domains+ips).all { it.length<=512 })
            return GeoRequirements(domains,ips)
        }
    }
}
