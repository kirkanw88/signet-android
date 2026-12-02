package com.signet.client.vpn

internal object ProbeFreshness {
    const val TTL_MS = 60_000L
    fun isFresh(checkedAt: Long, now: Long, successful: Boolean, sameMode: Boolean): Boolean =
        successful && sameMode && checkedAt > 0 && now >= checkedAt && now - checkedAt < TTL_MS
}
