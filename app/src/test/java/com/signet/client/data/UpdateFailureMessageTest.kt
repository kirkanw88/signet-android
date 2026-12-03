package com.signet.client.data

import org.junit.Assert.*
import org.junit.Test

class UpdateFailureMessageTest {
    @Test fun signatureMismatchDoesNotMasqueradeAsChecksumOrNetworkFailure() {
        val signature=updateFailureMessage(IllegalArgumentException("APK_SIGNATURE"))
        assertTrue(signature.contains("Подпись"))
        assertFalse(signature.contains("контрольной суммы"))
        assertNotEquals(signature,updateFailureMessage(IllegalArgumentException("APK_ABI")))
        assertNotEquals(signature,updateFailureMessage(IllegalArgumentException("APK_DOWNGRADE")))
    }
    @Test fun unknownExceptionContentsAreNeverExposedToUser() {
        val secret="https://private.example/subscription?token=secret-value"
        assertFalse(updateFailureMessage(IllegalStateException(secret)).contains(secret))
        assertFalse(updateFailureMessage(IllegalArgumentException(secret)).contains(secret))
    }
}
