package com.signet.core

import org.junit.Test
import kotlin.test.*

class AutomationTokenTest {
    @Test fun requiresExplicitCapabilityAndSupportsRevocation() {
        val token=AutomationToken.create();val other=AutomationToken.create()
        assertNotEquals(token,other)
        assertEquals(43,token.length)
        assertTrue(AutomationToken.authorized(token,AutomationToken.hash(token)))
        assertFalse(AutomationToken.authorized(other,AutomationToken.hash(token)))
        assertFalse(AutomationToken.authorized(token,null))
        assertFalse(AutomationToken.authorized(null,AutomationToken.hash(token)))
        assertFalse(AutomationToken.authorized("",AutomationToken.hash(token)))
        assertFalse(AutomationToken.authorized("x".repeat(10000),AutomationToken.hash(token)))
    }
}
