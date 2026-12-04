package com.signet.client

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.signet.client.data.Repository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import java.util.UUID

/** Acceptance tests for Universal only. Production subscriptions and servers are never used. */
@RunWith(AndroidJUnit4::class)
class UniversalUiSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun settingsBackAndManualImport() {
        Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".external"))
        compose.mainClock.advanceTimeBy(6000)
        compose.waitUntil(20_000){compose.onAllNodesWithTag("startup-overlay").fetchSemanticsNodes().isEmpty()}
        compose.onNodeWithText("Не подключено").assertExists()
        compose.onNodeWithText("ВАША ПЛАНЕТА").assertDoesNotExist()
        compose.onNodeWithText("SIGNET / EARTH").assertDoesNotExist()
        compose.onNodeWithText("ПРОВЕДИТЕ ВЛЕВО ИЛИ ВПРАВО").assertDoesNotExist()
        compose.onNodeWithTag("home-add-subscription-card").assertDoesNotExist()
        compose.onNodeWithTag("home-connect").assertExists()
        compose.onNodeWithText("Добавить подписку").assertExists()
        compose.onNodeWithContentDescription("Настройки").performClick()
        listOf("Оформление","Маршрутизация","Приложения","Настройки Ping","Автоподключение",
            "Проверить обновления","Журнал подключения","Частичный сброс","Полный сброс").forEach {
            compose.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
        for(label in listOf("DNS","Сетевое ядро","Proxy Only","Управление из Tasker")){
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val repository=get<Repository>(Repository::class.java)
        val before=repository.state.value.settings
        try {
            for((theme,label) in listOf("light" to "Светлое","dark" to "Тёмное","system" to "Системное")){
                compose.onNodeWithText(label).performScrollTo().performClick()
                compose.waitUntil(5_000){repository.state.value.settings.theme==theme}
                compose.onNodeWithText(label).assertIsSelected()
            }
            val presets=com.signet.core.RoutingPresets.choices.filterKeys { it!="custom" }
            for((preset,label) in presets){
                compose.onNodeWithText(label).performScrollTo().performClick()
                compose.waitUntil(5_000){repository.state.value.settings.routingPreset==preset}
                compose.onNodeWithText(label).assertIsSelected()
            }
            compose.activityRule.scenario.recreate()
            val saved=runBlocking { com.signet.client.data.SettingsStore(context).load() }
            assertEquals("system",saved.theme)
            assertEquals(presets.keys.last(),saved.routingPreset)
        } finally { runBlocking { repository.settings(before) } }
        compose.onNodeWithText("Журнал подключения").performScrollTo().performClick()
        compose.onNodeWithText("Экспорт").assertExists()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithContentDescription("Добавить подписку").performClick()
        compose.onNodeWithText("Добавить вручную").performClick()
        compose.onNodeWithText("Ссылка или конфигурация").assertExists()
        compose.onNodeWithText("Разрешить OAuth-доступ XDrive из этой подписки").assertDoesNotExist()
        compose.onNodeWithText("Ключ AGE · если требуется").assertDoesNotExist()
        compose.onNodeWithText("Дополнительные параметры").performClick()
        compose.onNodeWithText("Разрешить OAuth-доступ XDrive из этой подписки").assertExists()
        compose.onNodeWithText("Ключ AGE · если требуется").assertExists()
        compose.onNodeWithText("Скрыть дополнительные параметры").performClick()
        compose.onNodeWithText("Ключ AGE · если требуется").assertDoesNotExist()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithContentDescription("Добавить подписку").assertExists()
    }

    @Test fun independentProviderGroupsAndSelection() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".external"))
        val repository = get<Repository>(Repository::class.java)
        repository.awaitReady()
        val existing = repository.state.value.subscriptions.map { it.id }.toSet()
        val originalSelection = repository.state.value.selected
        val token = UUID.randomUUID().toString().take(8)
        fun fixture(name: String) = JSONObject()
            .put("remarks", name)
            .put("outbounds", JSONArray().put(
                JSONObject().put("tag", "proxy").put("protocol", "socks")
                    .put("settings", JSONObject().put("servers", JSONArray().put(
                        JSONObject().put("address", "127.0.0.1").put("port", 10888)
                    )))
            )).toString()
        try {
            repository.import(fixture("Provider-A-$token"))
            repository.import(fixture("Provider-B-$token"))
            val added = repository.state.value.subscriptions.filter { it.id !in existing }
            assertEquals("Two independent provider sources", 2, added.size)
            assertNotEquals(added[0].id, added[1].id)
            val first = added.first { it.title.contains("Provider-A") }
            val second = added.first { it.title.contains("Provider-B") }
            repository.toggleSubscription(first.id)
            assertTrue(first.id in repository.state.value.settings.collapsedSubscriptions)
            assertFalse(second.id in repository.state.value.settings.collapsedSubscriptions)
            repository.select(second.servers.single().id)
            assertEquals(second.servers.single().id, repository.state.value.selected)
            repository.favorite(second.servers.single().id)
            assertTrue(repository.state.value.servers.single { it.id==second.servers.single().id }.favorite)
            repository.favorite(second.servers.single().id)
            assertFalse(repository.state.value.servers.single { it.id==second.servers.single().id }.favorite)
            repository.toggleSubscription(first.id)
            assertFalse(first.id in repository.state.value.settings.collapsedSubscriptions)
        } finally {
            repository.state.value.subscriptions.filter { it.id !in existing }.forEach { repository.remove(it.id) }
            originalSelection?.takeIf { id -> repository.state.value.servers.any { it.id == id } }?.let { repository.select(it) }
        }
    }
    @Test fun deletingOneProviderDoesNotDestroyAnotherProviderOrItsSelection() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".external"))
        val repository = get<Repository>(Repository::class.java)
        repository.awaitReady()
        val existing = repository.state.value.subscriptions.map { it.id }.toSet()
        val originalSelection = repository.state.value.selected
        val token = UUID.randomUUID().toString().take(8)
        fun fixture(name:String, port:Int)=JSONObject()
            .put("remarks",name)
            .put("outbounds",JSONArray().put(
                JSONObject().put("tag","proxy").put("protocol","socks")
                    .put("settings",JSONObject().put("servers",JSONArray().put(
                        JSONObject().put("address","127.0.0.1").put("port",port)
                    )))
            )).toString()
        try {
            repository.import(fixture("Leave-$token",10887))
            repository.import(fixture("Remove-$token",10888))
            val added = repository.state.value.subscriptions.filter { it.id !in existing }
            assertEquals(2, added.size)
            val keep=added.single { it.title=="Leave-$token" }
            val drop=added.single { it.title=="Remove-$token" }
            repository.pinSubscription(keep.id)
            repository.pinSubscription(drop.id)
            repository.toggleSubscription(drop.id)
            repository.favorite(keep.servers.single().id)
            repository.select(keep.servers.single().id)
            repository.remove(drop.id)
            val after=repository.state.value
            assertTrue(after.subscriptions.any { it.id==keep.id })
            assertFalse(after.subscriptions.any { it.id==drop.id })
            assertEquals(keep.servers.single().id,after.selected)
            assertTrue(after.servers.single { it.id==keep.servers.single().id }.favorite)
            assertEquals(setOf(keep.id),after.settings.pinnedSubscriptions.intersect(setOf(keep.id,drop.id)))
            assertFalse(drop.id in after.settings.collapsedSubscriptions)
            assertFalse(drop.id in after.settings.pinnedSubscriptions)
            repository.remove(keep.id)
            assertNull(repository.state.value.selected?.takeIf { it==keep.servers.single().id })
        } finally {
            repository.state.value.subscriptions.filter { it.id !in existing }.forEach { repository.remove(it.id) }
            originalSelection?.takeIf { id -> repository.state.value.servers.any { it.id == id } }?.let { repository.select(it) }
        }
    }

    @Test fun failedProviderRefreshRetainsProfilesSelectionAndOtherSources() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".external"))
        val repository = get<Repository>(Repository::class.java)
        repository.awaitReady()
        val originalIds=repository.state.value.subscriptions.map { it.id }.toSet()
        val originalSelection=repository.state.value.selected
        val token=UUID.randomUUID().toString().take(8)
        fun fixture(name:String,port:Int)=JSONObject()
            .put("remarks",name)
            .put("outbounds",JSONArray().put(
                JSONObject().put("tag","proxy").put("protocol","socks")
                    .put("settings",JSONObject().put("servers",JSONArray().put(
                        JSONObject().put("address","127.0.0.1").put("port",port)
                    )))
            )).toString()
        try {
            repository.import(fixture("Refresh-A-$token",10881))
            repository.import(fixture("Refresh-B-$token",10882))
            val before=repository.state.value.subscriptions.filter { it.id !in originalIds }
            assertEquals(2,before.size)
            val first=before.single { it.title=="Refresh-A-$token" }
            val second=before.single { it.title=="Refresh-B-$token" }
            val firstServer=first.servers.single()
            repository.select(firstServer.id)
            repository.favorite(firstServer.id)
            val favoriteSnapshot=repository.state.value.subscriptions.single { it.id==first.id }.servers.single()
            assertTrue(favoriteSnapshot.favorite)
            // Invalid JSON simulates a broken provider response without contacting any real endpoint.
            repository.import("{\"outbounds\":[",existingId=first.id)
            val failed=repository.state.value
            val saved=failed.subscriptions.single { it.id==first.id }
            assertEquals(firstServer.id,failed.selected)
            assertEquals(favoriteSnapshot.id,saved.servers.single().id)
            assertEquals(favoriteSnapshot.config,saved.servers.single().config)
            assertTrue(saved.servers.single().favorite)
            assertNotNull("Show source-specific refresh failure",saved.error)
            assertEquals(second,failed.subscriptions.single { it.id==second.id })
            // A valid response for the same source must clear its error and keep identity.
            repository.import(fixture("Refresh-A-$token",10881),existingId=first.id)
            val recovered=repository.state.value
            val restored=recovered.subscriptions.single { it.id==first.id }
            assertNull(restored.error)
            assertEquals(firstServer.id,recovered.selected)
            assertEquals(firstServer.id,restored.servers.single().id)
            assertTrue(restored.servers.single().favorite)
            assertEquals(second,recovered.subscriptions.single { it.id==second.id })
        } finally {
            repository.state.value.subscriptions.filter { it.id !in originalIds }.forEach { repository.remove(it.id) }
            originalSelection?.takeIf { id->repository.state.value.servers.any { it.id==id } }?.let { repository.select(it) }
        }
    }

}
