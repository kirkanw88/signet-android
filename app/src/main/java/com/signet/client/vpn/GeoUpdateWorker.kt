package com.signet.client.vpn

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.signet.client.data.SettingsStore
import com.signet.client.data.awaitResponse
import com.signet.client.data.readLimited
import com.signet.core.UpdateTransfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

class GeoUpdateWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    private suspend fun download(client:OkHttpClient,url:String):Response {
        var next=url
        repeat(6) {
            require(UpdateTransfer.trustedHop(next))
            val response=client.newCall(Request.Builder().url(next).build()).awaitResponse()
            if(response.code !in 300..399)return response
            response.use {
                next=it.request.url.resolve(it.header("Location")?:error("GEO_REDIRECT"))?.toString()?:error("GEO_REDIRECT")
            }
        }
        error("GEO_REDIRECT_LIMIT")
    }
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!SettingsStore(applicationContext).load().geoAutoUpdate) return@withContext Result.success()
        val root = File(applicationContext.filesDir,"geo-updates").apply { mkdirs() }
        val stage = File(root,"stage-"+UUID.randomUUID()).apply { mkdirs() }
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(90,TimeUnit.SECONDS).build()
        try {
            com.signet.client.data.ConnectionLog.add("GEO","UPDATE_STARTED")
            for ((name,project) in listOf("geoip.dat" to "geoip","geosite.dat" to "domain-list-community")) {
                val asset = if(project=="geoip") name else "dlc.dat"
                val url = "https://github.com/v2fly/"+project+"/releases/latest/download/"+asset
                val expected = download(client,url+".sha256sum").use {
                    check(it.isSuccessful)
                    checkNotNull(it.body).byteStream().use { input ->
                        String(input.readLimited(4096),Charsets.UTF_8).trim().split(Regex("\\s+")).first().lowercase()
                    }
                }
                check(expected.matches(Regex("[0-9a-f]{64}")))
                val digest=MessageDigest.getInstance("SHA-256")
                download(client,url).use { response ->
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
                File(stage,"$name.sha256").writeText(expected)
            }
            val repository=org.koin.java.KoinJavaComponent.get<com.signet.client.data.Repository>(com.signet.client.data.Repository::class.java)
            val state=repository.awaitReady()
            val requirements=com.signet.core.GeoRequirements.collect(state.servers.asSequence().map {
                com.signet.core.RoutingPresets.apply(it,state.settings.routingPreset).config
            })
            check(validateGeo(applicationContext,stage,requirements)) { "GEO_NATIVE_PARSE" }
            if(!SettingsStore(applicationContext).load().geoAutoUpdate)return@withContext Result.success()
            // Publish a complete immutable pair; existing core sessions keep their own directory.
            GeoAssets.publish(applicationContext,stage)
            com.signet.client.data.ConnectionLog.add("GEO","UPDATE_PUBLISHED")
            Result.success()
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) {
            com.signet.client.data.ConnectionLog.add("GEO","UPDATE_FAILED",e.javaClass.simpleName)
            if(runAttemptCount<2)Result.retry() else Result.failure()
        }
        finally { stage.deleteRecursively();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown() }
    }
}
