package com.signet.client

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signet.client.data.Repository
import com.signet.client.data.Settings
import com.signet.client.data.Vault
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import java.io.File

/** Uses only APIs present at 5ad6174; the same test APK runs before and after install -r. */
@RunWith(AndroidJUnit4::class)
class UpgradeCompatibilityTest {
    @Test fun upgradeRetainsInstallationSubscriptionsSettingsAndHistory()=runBlocking<Unit> {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val stage=InstrumentationRegistry.getArguments().getString("upgradeStage")
        require(stage in setOf("before","after"))
        val repository=get<Repository>(Repository::class.java)
        val vault=get<Vault>(Vault::class.java)
        repository.awaitReady()
        val marker=File(context.filesDir,"upgrade-test-private.json")
        suspend fun installation()=JSONObject(requireNotNull(vault.read())).getString("installation")
        if(stage=="before") {
            @Suppress("DEPRECATION") val version=context.packageManager.getPackageInfo(context.packageName,0).versionCode
            assertEquals("Wrong baseline versionCode",28,version)
            assertTrue("Upgrade fixture requires a clean emulator",repository.state.value.subscriptions.isEmpty())
            repository.import("""{"remarks":"UPGRADE-FIXTURE","outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]}}]}""")
            val sub=repository.state.value.subscriptions.single()
            val server=sub.servers.single()
            repository.select(server.id);repository.favorite(server.id);repository.success(server.id)
            repository.pinSubscription(sub.id);repository.toggleSubscription(sub.id)
            repository.settings(repository.state.value.settings.copy(
                theme="light",dns="9.9.9.9",proxyOnly=true,autoConnect=true,connectOnBoot=true
            ))
            context.getSharedPreferences("automation-v1",0).edit().putString("capabilityHash","legacy-fixture").commit()
            marker.writeText(JSONObject().put("installation",installation()).put("subscription",sub.id)
                .put("server",server.id).put("config",server.config).toString())
        } else {
            @Suppress("DEPRECATION") val version=context.packageManager.getPackageInfo(context.packageName,0).versionCode
            assertEquals("Wrong upgrade version",290003,version)
            val expected=JSONObject(marker.readText())
            val state=repository.state.value
            val sub=state.subscriptions.single()
            val server=sub.servers.single()
            // Boolean assertions keep fixture identifiers/configuration out of failure logs.
            assertTrue("HWID changed across APK update",installation()==expected.getString("installation"))
            assertTrue("Subscription ID changed",sub.id==expected.getString("subscription"))
            assertTrue("Selection changed",state.selected==expected.getString("server"))
            assertTrue("Configuration changed",server.config==expected.getString("config"))
            assertTrue("Favorite lost",server.favorite);assertEquals("History lost",1,server.successes)
            assertTrue(sub.id in state.settings.pinnedSubscriptions)
            assertTrue(sub.id in state.settings.collapsedSubscriptions)
            assertEquals("light",state.settings.theme);assertEquals("9.9.9.9",state.settings.dns)
            assertFalse(state.settings.proxyOnly)
            assertFalse(state.settings.autoConnect)
            assertFalse(state.settings.connectOnBoot)
            assertTrue(context.getSharedPreferences("automation-v1",0).all.isEmpty())
            val external=android.content.Intent(context.packageName+".AUTOMATION").setPackage(context.packageName)
            assertTrue(context.packageManager.queryBroadcastReceivers(external,0).isEmpty())
            repository.reset(false)
            assertTrue("Partial reset changed HWID",installation()==expected.getString("installation"))
            assertTrue("Partial reset removed subscriptions",repository.state.value.subscriptions.size==1)
            repository.reset(true)
            assertTrue("Full reset changed installation HWID",installation()==expected.getString("installation"))
            assertTrue(repository.state.value.subscriptions.isEmpty())
            assertNull("Clearing subscriptions must clear selection",repository.state.value.selected)
            marker.delete()
        }
    }
}
