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
}
