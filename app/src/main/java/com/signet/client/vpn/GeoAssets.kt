package com.signet.client.vpn

import android.content.Context
import android.util.AtomicFile
import com.signet.core.VerifiedAssets
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** Immutable generations with cross-process leases and one retained rollback pair. */
object GeoAssets {
    private val names=listOf("geoip.dat","geosite.dat")
    private val generation=Regex("generation-[0-9a-f-]{36}")
    private var ready:File?=null
    private fun root(context:Context)=File(context.filesDir,"geo-updates").apply { mkdirs() }
    private fun pointer(root:File,name:String)=AtomicFile(File(root,name))
    private fun read(root:File,name:String):String?=runCatching {
        String(pointer(root,name).readFully(),Charsets.UTF_8).trim().takeIf { generation.matches(it) }
    }.getOrNull()
    private fun write(root:File,name:String,value:String) {
        val marker=pointer(root,name);val output=marker.startWrite()
        try { output.write(value.toByteArray(Charsets.UTF_8));marker.finishWrite(output) }
        catch(e:Exception) { marker.failWrite(output);throw e }
    }
    private fun sha(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun valid(dir:File)=runCatching {
        for(asset in names) {
            val file=File(dir,asset)
            require(file.isFile&&file.length() in 1025L..(64L*1024*1024))
            require(sha(file)==File(dir,"$asset.sha256").readText().trim())
        }
        true
    }.getOrDefault(false)
    @Synchronized private fun <T> locked(context:Context,block:(File)->T):T {
        val root=root(context)
        return RandomAccessFile(File(root,".lock"),"rw").use { file ->
            file.channel.lock().use { block(root) }
        }
    }
    @Synchronized fun bundled(context:Context):File {
        ready?.let{return it}
        return VerifiedAssets.prepare(File(context.filesDir,"geo"),names){context.assets.open(it)}.also{ready=it}
    }
    class Lease internal constructor(val directory:File,private val release:()->Unit):Closeable {
        override fun close()=release()
    }
    private fun lease(directory:File):Lease {
        val file=RandomAccessFile(File(directory,".lease"),"rw")
        try {
            val lock=file.channel.lock(0,Long.MAX_VALUE,true)
            return Lease(directory) { try { lock.release() } finally { file.close() } }
        } catch(e:Exception) { file.close();throw e }
    }
    fun acquire(context:Context,updates:Boolean):Lease=locked(context) { root ->
        if(!updates)return@locked Lease(bundled(context)) {}
        val current=read(root,"current")
        val name=listOfNotNull(current,read(root,"previous")).distinct().firstOrNull { valid(File(root,it)) }
        if(name==null)return@locked Lease(bundled(context)) {}
        if(name!=current)write(root,"current",name)
        lease(File(root,name))
    }

    /** Test profile compatibility outside the global lock while pinning its exact files. */
    fun acquireValidated(context:Context,updates:Boolean,validate:(File)->Unit):Lease {
        val candidates=if(updates)locked(context) { root ->
            listOfNotNull(read(root,"current")?.let{it to "CURRENT"},
                read(root,"previous")?.let{it to "PREVIOUS"}).distinctBy{it.first}
        }else emptyList()
        fun validateLease(candidate:Lease,label:String):Lease? {
            try {
                validate(candidate.directory)
                com.signet.client.data.ConnectionLog.add("GEO","ACTIVE_GENERATION",label)
                return candidate
            }catch(error:Throwable){
                try { candidate.close() } catch(closeError:Exception) { error.addSuppressed(closeError) }
                if(error !is CoreFailure||error.code!="GEO_ASSET_ERROR"||label=="BUNDLED")throw error
                com.signet.client.data.ConnectionLog.add("GEO","GENERATION_INCOMPATIBLE",label)
                return null
            }
        }
        for((name,label) in candidates){
            val candidate=locked(context) { root ->
                val dir=File(root,name)
                if(valid(dir))lease(dir) else null
            }
            if(candidate==null){
                com.signet.client.data.ConnectionLog.add("GEO","GENERATION_INVALID",label)
            }else{
                validateLease(candidate,label)?.let{return it}
            }
        }
        return checkNotNull(validateLease(Lease(bundled(context)){},"BUNDLED"))
    }
    fun prepare(context:Context):File=locked(context) { root ->
        listOfNotNull(read(root,"current"),read(root,"previous")).map { File(root,it) }
            .firstOrNull(::valid)?:bundled(context)
    }
    fun publish(context:Context,stage:File)=locked(context) { root ->
        require(stage.canonicalFile.parentFile==root.canonicalFile&&stage.name.startsWith("stage-"))
        require(valid(stage)) { "Geodata checksum sidecars required" }
        val destination=File(root,"generation-"+UUID.randomUUID())
        check(stage.renameTo(destination)) { "Cannot publish geodata" }
        val previous=read(root,"current")?.takeIf { valid(File(root,it)) }
        try {
            if(previous!=null)write(root,"previous",previous)
            write(root,"current",destination.name)
        } catch(e:Exception) { destination.deleteRecursively();throw e }
        val retained=setOfNotNull(destination.name,read(root,"previous"))
        root.listFiles()?.filter { it.isDirectory&&generation.matches(it.name)&&it.name !in retained }?.forEach { dir ->
            // A live core keeps a shared lease; never delete its assets underneath it.
            runCatching {
                RandomAccessFile(File(dir,".lease"),"rw").use { file ->
                    file.channel.tryLock()?.use { dir.deleteRecursively() }
                }
            }
        }
        root.listFiles()?.filter { it.isDirectory&&it.name.startsWith("stage-")&&
            System.currentTimeMillis()-it.lastModified()>2*24*60*60*1000L }?.forEach { it.deleteRecursively() }
    }
}
