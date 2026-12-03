package com.signet.client.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.signet.core.ApkIdentity
import com.signet.core.ReleaseVersion
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Android PackageInstaller still performs the authoritative cryptographic verification. */
internal object ApkPreflight {
    @Suppress("DEPRECATION")
    fun verify(context:Context, file:File, version:ReleaseVersion) {
        val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val manager=context.packageManager
        val archive=requireNotNull(manager.getPackageArchiveInfo(file.absolutePath,flags)) { "APK_PARSE" }
        val installed=manager.getPackageInfo(context.packageName,flags)
        val abis=ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory && it.name.matches(Regex("lib/[^/]+/[^/]+\\.so")) }
                .map { it.name.split('/')[1] }.toSet()
        }
        identity(archive,abis).requireUpgrade(identity(installed,emptySet()),version,Build.SUPPORTED_ABIS.toSet())
    }
    @Suppress("DEPRECATION")
    private fun identity(info:PackageInfo,abis:Set<String>):ApkIdentity {
        val signatures=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners else info.signatures
        val certificates=signatures.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        }.toSet()
        return ApkIdentity(info.packageName,info.versionName.orEmpty(),if(Build.VERSION.SDK_INT>=28)info.longVersionCode else info.versionCode.toLong(),certificates,abis)
    }
}
