package com.signet.client

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signet.client.data.ApkPreflight
import com.signet.client.vpn.*
import com.signet.core.ReleaseVersion
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StabilityIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolated():ContextWrapper {
        val directory=File(context.cacheDir,"geo-test-"+UUID.randomUUID()).apply { mkdirs() }
        return object:ContextWrapper(context) { override fun getFilesDir()=directory }
    }
    private fun stage(context:Context,real:Boolean=false):File {
        val root=File(context.filesDir,"geo-updates").apply { mkdirs() }
        val stage=File(root,"stage-"+UUID.randomUUID()).apply { mkdirs() }
        for(name in listOf("geoip.dat","geosite.dat")) {
            val file=File(stage,name)
            if(real)context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
            else file.writeBytes(ByteArray(2048){7})
            val hash=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}
            File(stage,"$name.sha256").writeText(hash)
        }
        return stage
    }
    @Test fun activeGenerationSurvivesPublicationAndOldOnesArePruned() {
        val sandbox=isolated()
        try {
            GeoAssets.publish(sandbox,stage(sandbox))
            val lease=GeoAssets.acquire(sandbox,true)
            val active=lease.directory
            try {
                repeat(3){GeoAssets.publish(sandbox,stage(sandbox))}
                assertTrue("Active assets deleted",File(active,"geoip.dat").isFile)
            } finally {lease.close()}
            GeoAssets.publish(sandbox,stage(sandbox))
            val generations=File(sandbox.filesDir,"geo-updates").listFiles()!!.filter { it.name.startsWith("generation-") }
            assertEquals(2,generations.size)
            assertFalse(active.exists())
        } finally {sandbox.filesDir.deleteRecursively()}
    }
    @Test fun corruptedCurrentGenerationRollsBackWithoutChangingPreviousAssets() {
        val sandbox=isolated()
        try {
            GeoAssets.publish(sandbox,stage(sandbox))
            val previous=GeoAssets.prepare(sandbox)
            GeoAssets.publish(sandbox,stage(sandbox))
            val current=GeoAssets.prepare(sandbox)
            File(current,"geoip.dat").writeText("corrupted")
            GeoAssets.acquire(sandbox,true).use {assertEquals(previous,it.directory)}
            assertEquals(previous,GeoAssets.prepare(sandbox))
        } finally {sandbox.filesDir.deleteRecursively()}
    }
    @Test fun invalidChecksumCannotReplaceActiveGeneration() {
        val sandbox=isolated()
        try {
            GeoAssets.publish(sandbox,stage(sandbox))
            val original=GeoAssets.prepare(sandbox)
            val bad=stage(sandbox);File(bad,"geoip.dat.sha256").writeText("0".repeat(64))
            try {GeoAssets.publish(sandbox,bad);fail("Accepted checksum mismatch")}catch(_:IllegalArgumentException){}
            assertEquals(original,GeoAssets.prepare(sandbox))
        } finally {sandbox.filesDir.deleteRecursively()}
    }
    @Test fun nativeParserAcceptsBundledGeodataInIsolatedProcess()=runBlocking {
        val stage=stage(context,true)
        try {assertTrue("Native Geo validation failed",validateGeo(context,stage))}finally{stage.deleteRecursively()}
    }
    @Test fun nativeParserRejectsGarbageDespiteMatchingChecksum()=runBlocking {
        val stage=stage(context)
        try {assertEquals("Native parser must reject garbage, not merely fail IPC",GeoValidationResult.INVALID,validateGeoResult(context,stage))}finally{stage.deleteRecursively()}
    }
    @Test fun apkPreflightRejectsInstalledVersionAndTestPackage() {
        fun rejected(path:String,reason:String) {
            try {ApkPreflight.verify(context,File(path),ReleaseVersion.parse(BuildConfig.VERSION_NAME));fail("Accepted $reason")}
            catch(error:IllegalArgumentException){assertEquals(reason,error.message)}
        }
        rejected(context.applicationInfo.sourceDir,"APK_DOWNGRADE")
        rejected(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir,"APK_PACKAGE")
    }
    @Test fun automationStoresOnlyHashAndRevocationRejectsOldCapability() {
        val prefs=context.getSharedPreferences("automation-v1",Context.MODE_PRIVATE)
        val original=prefs.getString("capabilityHash",null)
        try {
            AutomationAccess.disable(context)
            assertFalse(AutomationAccess.authorize(context,"a".repeat(43)))
            val token=AutomationAccess.enable(context)
            assertTrue(AutomationAccess.authorize(context,token))
            assertFalse(prefs.all.values.any { it.toString().contains(token) })
            AutomationAccess.disable(context)
            assertFalse(AutomationAccess.authorize(context,token))
        } finally {prefs.edit().putString("capabilityHash",original).commit()}
    }
    @Test fun unauthorizedAutomationDoesNotControlConnection()=runBlocking {
        val before=VpnState.status.value
        context.sendBroadcast(Intent(context,AutomationReceiver::class.java).setAction(context.packageName+".AUTOMATION")
            .putExtra("token","invalid").putExtra("command","CONNECT"))
        kotlinx.coroutines.delay(300)
        assertEquals(before,VpnState.status.value)
    }
    @Test fun authorizedAutomationSelectsConnectsTogglesStopsAndRevokes()=runBlocking<Unit> {
        val repository=org.koin.java.KoinJavaComponent.get<com.signet.client.data.Repository>(com.signet.client.data.Repository::class.java)
        val before=repository.awaitReady()
        val prefs=context.getSharedPreferences("automation-v1",Context.MODE_PRIVATE)
        val originalHash=prefs.getString("capabilityHash",null)
        repository.import("""{"remarks":"AUTOMATION-FIXTURE","outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":10888,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]}}]}""")
        val sub=repository.state.value.subscriptions.last();val server=sub.servers.single()
        suspend fun command(token:String,action:String,requireSuccess:Boolean=true):android.os.Bundle {
            val response=kotlinx.coroutines.CompletableDeferred<android.os.Bundle>()
            val callback=object:android.os.ResultReceiver(android.os.Handler(android.os.Looper.getMainLooper())) {
                override fun onReceiveResult(code:Int,data:android.os.Bundle?) {
                    if(data!=null&&(code==0||!requireSuccess))response.complete(data) else response.completeExceptionally(IllegalStateException("AUTOMATION_REJECTED"))
                }
            }
            // Cross-package clients must transmit the framework parcelable, not their private subclass.
            val parcel=android.os.Parcel.obtain()
            val remote=try {
                callback.writeToParcel(parcel,0);parcel.setDataPosition(0)
                android.os.ResultReceiver.CREATOR.createFromParcel(parcel)
            } finally {parcel.recycle()}
            context.sendBroadcast(Intent(context,AutomationReceiver::class.java).setAction(context.packageName+".AUTOMATION")
                .putExtra("token",token).putExtra("command",action).putExtra("serverId",server.id).putExtra("result",remote))
            return kotlinx.coroutines.withTimeout(10000){response.await()}
        }
        suspend fun connected() {
            val status=kotlinx.coroutines.withTimeout(40_000){VpnState.status.first{it.phase in setOf(VpnPhase.CONNECTED,VpnPhase.ERROR)}}
            assertEquals("Authorized automation did not connect",VpnPhase.CONNECTED,status.phase)
        }
        try {
            repository.select(server.id)
            repository.settings(before.settings.copy(proxyOnly=false,reconnect=false,connectOnBoot=false,connectionCheckUrl="https://example.com"))
            val token=AutomationAccess.enable(context)
            fun shell(command:String)=android.os.ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes() }
            try {
                shell("appops set ${context.packageName} ACTIVATE_VPN deny")
                repository.settings(repository.state.value.settings.copy(proxyOnly=true))
                assertEquals("Proxy mode must not bypass Android consent","CONSENT_REQUIRED",command(token,"CONNECT",false).getString("result"))
                assertEquals(VpnPhase.DISCONNECTED,VpnState.status.value.phase)
            } finally {
                shell("appops set ${context.packageName} ACTIVATE_VPN allow")
                repository.settings(repository.state.value.settings.copy(proxyOnly=false))
            }
            val status=command(token,"STATUS")
            assertTrue("Disconnected selection must be accessible without connecting",status.getString("selectedServerId")==server.id)
            assertTrue(status.keySet().all { it in setOf("result","phase","tunActive","proxyOnly","serverId","selectedServerId") })
            command(token,"SELECT")
            command(token,"CONNECT");connected()
            assertTrue(command(token,"STATUS").getBoolean("tunActive"))
            command(token,"TOGGLE")
            kotlinx.coroutines.withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            command(token,"TOGGLE");connected()
            command(token,"DISCONNECT")
            kotlinx.coroutines.withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            AutomationAccess.disable(context)
            context.sendBroadcast(Intent(context,AutomationReceiver::class.java).setAction(context.packageName+".AUTOMATION")
                .putExtra("token",token).putExtra("command","CONNECT"))
            kotlinx.coroutines.delay(500)
            assertEquals("Revoked capability controlled VPN",VpnPhase.DISCONNECTED,VpnState.status.value.phase)
        } finally {
            context.startService(Intent(context,SignetVpnService::class.java).setAction("STOP"))
            kotlinx.coroutines.withTimeout(15_000){VpnState.status.first{it.phase==VpnPhase.DISCONNECTED}}
            repository.remove(sub.id);repository.settings(before.settings)
            before.selected?.let { repository.select(it) }
            prefs.edit().putString("capabilityHash",originalHash).commit()
        }
    }
}
