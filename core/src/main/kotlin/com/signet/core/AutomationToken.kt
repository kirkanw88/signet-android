package com.signet.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object AutomationToken {
    fun create():String=ByteArray(32).also { SecureRandom().nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    fun hash(token:String):String=MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    fun authorized(token:String?,storedHash:String?):Boolean {
        if(token==null||!token.matches(Regex("[A-Za-z0-9_-]{43}"))||storedHash==null||!storedHash.matches(Regex("[0-9a-f]{64}")))return false
        return MessageDigest.isEqual(hash(token).toByteArray(Charsets.US_ASCII),storedHash.toByteArray(Charsets.US_ASCII))
    }
}
