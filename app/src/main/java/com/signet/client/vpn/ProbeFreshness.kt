package com.signet.client.vpn

internal object ProbeFreshness {
    const val TTL_MS = 60_000L
    fun isFresh(checkedAt: Long, now: Long, successful: Boolean, sameMode: Boolean): Boolean =
        successful && sameMode && checkedAt > 0 && now >= checkedAt && now - checkedAt < TTL_MS

    // Length prefixes avoid ambiguous concatenation; no profile/URL is stored in this key.
    fun fingerprint(config: String, options: String, network: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for (part in listOf(config, options, network)) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
