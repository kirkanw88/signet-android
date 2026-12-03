package com.signet.core

import org.junit.Test
import kotlin.test.assertFailsWith

class ApkIdentityTest {
    private val current=ApkIdentity("com.signet.client.external","0.2.26",28,setOf("certificate"),setOf("arm64-v8a"))
    private val next=current.copy(versionName="0.2.29",versionCode=290000)
    private fun verify(candidate:ApkIdentity)=candidate.requireUpgrade(current,ReleaseVersion.parse("0.2.29"),setOf("arm64-v8a"))
    @Test fun permitsSameSignerPackageAndCompatibleArchitectureUpgrade()=verify(next)
    @Test fun rejectsWrongPackage() { assertFailsWith<IllegalArgumentException>{verify(next.copy(packageName="other"))} }
    @Test fun rejectsDowngradeAndEqualCode() {
        for(code in listOf(27L,28L))assertFailsWith<IllegalArgumentException>{verify(next.copy(versionCode=code))}
    }
    @Test fun rejectsWrongOrMissingCertificate() {
        for(certs in listOf(emptySet(),setOf("attacker"),setOf("certificate","attacker")))
            assertFailsWith<IllegalArgumentException>{verify(next.copy(certificates=certs))}
    }
    @Test fun rejectsUnexpectedVersionAndWrongAbi() {
        assertFailsWith<IllegalArgumentException>{verify(next.copy(versionName="0.2.28"))}
        assertFailsWith<IllegalArgumentException>{verify(next.copy(abis=setOf("x86_64")))}
        assertFailsWith<IllegalArgumentException>{verify(next.copy(abis=emptySet()))}
    }
}
