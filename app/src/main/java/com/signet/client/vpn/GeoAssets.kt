package com.signet.client.vpn

import android.content.Context
import android.util.AtomicFile
import com.signet.core.VerifiedAssets
import java.io.File
import java.util.UUID
import java.security.MessageDigest

object GeoAssets {
    private val names=listOf("geoip.dat","geosite.dat")
    private var ready:File?=null
    private fun root(context:Context)=File(context.filesDir,"geo-updates")
    private fun pointer(context:Context)=AtomicFile(File(root(context),"current"))
    private fun sha(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private var verified:File?=null
    @Synchronized fun bundled(context:Context):File {
        ready?.let{return it}
        return VerifiedAssets.prepare(File(context.filesDir,"geo"),names){context.assets.open(it)}.also{ready=it}
    }
    @Synchronized fun prepare(context:Context):File {
        val candidate=runCatching {
            val name=String(pointer(context).readFully(),Charsets.UTF_8).trim()
            require(name.matches(Regex("generation-[0-9a-f-]{36}")))
            val dir=File(root(context),name)
            if(verified!=dir){
                for(asset in names){
                    val file=File(dir,asset)
                    require(file.isFile && file.length() in 1025L..(64L*1024*1024))
                    require(sha(file)==File(dir,asset+".sha256").readText().trim())
                }
                verified=dir
            }
            dir
        }.getOrNull()
        return candidate?:bundled(context)
    }
    @Synchronized fun publish(context:Context,stage:File) {
        for(asset in names){
            val file=File(stage,asset)
            require(file.isFile && file.length() in 1025L..(64L*1024*1024))
            File(stage,asset+".sha256").writeText(sha(file))
        }
        val destination=File(root(context),"generation-"+UUID.randomUUID())
        check(stage.renameTo(destination)){"Cannot publish geodata"}
        val marker=pointer(context)
        val output=marker.startWrite()
        try {
            output.write(destination.name.toByteArray(Charsets.UTF_8))
            marker.finishWrite(output)
        } catch(e:Exception) {
            marker.failWrite(output)
            destination.deleteRecursively()
            throw e
        }
        // Never delete a generation here: another process may still be using it.
    }
}
