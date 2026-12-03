package com.signet.core

/** Values are read from the signed archive, not from its release filename. */
data class ApkIdentity(val packageName:String, val versionName:String, val versionCode:Long,
    val certificates:Set<String>, val abis:Set<String>) {
    fun requireUpgrade(installed:ApkIdentity, expected:ReleaseVersion, supportedAbis:Set<String>) {
        require(packageName==installed.packageName) { "APK_PACKAGE" }
        require(versionCode>installed.versionCode) { "APK_DOWNGRADE" }
        require(ReleaseVersion.parse(versionName)==expected) { "APK_VERSION" }
        require(certificates.isNotEmpty() && certificates==installed.certificates) { "APK_SIGNATURE" }
        require(abis.isNotEmpty() && abis.any { it in supportedAbis }) { "APK_ABI" }
    }
}
