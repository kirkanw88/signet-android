package com.signet.client.vpn

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.signet.client.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

class GeoUpdateWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!SettingsStore(applicationContext).load().geoAutoUpdate) return@withContext Result.success()
        val root = File(applicationContext.filesDir,"geo-updates").apply { mkdirs() }
        val stage = File(root,"stage-"+UUID.randomUUID()).apply { mkdirs() }
        val client = OkHttpClient.Builder().callTimeout(90,TimeUnit.SECONDS).build()
        try {
            for ((name,project) in listOf("geoip.dat" to "geoip","geosite.dat" to "domain-list-community")) {
                val asset = if(project=="geoip") name else "dlc.dat"
                val url = "https://github.com/v2fly/"+project+"/releases/latest/download/"+asset
                val expected = client.newCall(Request.Builder().url(url+".sha256sum").build()).execute().use {
                    check(it.isSuccessful)
                    val stream=checkNotNull(it.body).byteStream()
                    val buffer=ByteArray(4096)
                    val count=stream.read(buffer)
                    check(count>0)
                    String(buffer,0,count,Charsets.UTF_8).trim().split(Regex("\\s+")).first().lowercase()
                }
                check(expected.matches(Regex("[0-9a-f]{64}")))
                val digest=MessageDigest.getInstance("SHA-256")
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    check(response.isSuccessful)
                    checkNotNull(response.body).byteStream().use { input ->
                        File(stage,name).outputStream().use { output ->
                            val buf=ByteArray(65536)
                            var total=0L
                            while(true) {
                                val n=input.read(buf)
                                if(n<0)break
                                total+=n
                                check(total<=64L*1024*1024)
                                digest.update(buf,0,n)
                                output.write(buf,0,n)
                            }
                            check(total>1024)
                        }
                    }
                }
                check(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==expected)
            }
            // Publish a complete immutable pair; existing core sessions keep their own directory.
            GeoAssets.publish(applicationContext,stage)
            Result.success()
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { Result.retry() }
        finally { stage.deleteRecursively();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown() }
    }
}
