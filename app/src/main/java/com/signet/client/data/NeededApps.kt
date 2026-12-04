package com.signet.client.data

import android.content.pm.PackageManager
import android.os.Process
import com.signet.client.BuildConfig

internal object NeededApps {
    // Keep these package names in the manifest queries for Android 11+ visibility.
    private val catalog = setOf(
        "ai.perplexity.app.android",
        "ai.x.grok",
        "ch.protonmail.android",
        "com.android.chrome",
        "com.android.vending",
        "com.anthropic.claude",
        "com.beszeldashboard.app",
        "com.brave.browser",
        "com.deepseek.chat",
        "com.discord",
        "com.facebook.katana",
        "com.google.android.apps.bard",
        "com.google.android.apps.docs",
        "com.google.android.apps.docs.editors.docs",
        "com.google.android.apps.docs.editors.sheets",
        "com.google.android.apps.googleassistant",
        "com.google.android.apps.maps",
        "com.google.android.apps.messaging",
        "com.google.android.apps.photos",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.translate",
        "com.google.android.apps.youtube.music",
        "com.google.android.gm",
        "com.google.android.googlequicksearchbox",
        "com.google.android.youtube",
        "com.instagram.android",
        "com.microsoft.emmx",
        "com.openai.chatgpt",
        "com.pixverseai.pixverse",
        "com.sec.android.app.sbrowser",
        "com.tradingview.tradingviewapp",
        "com.twitter.android",
        "com.valvesoftware.android.steam.community",
        "com.wallet.crypto.trustapp",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "kz.lava.bundle",
        "org.mozilla.firefox",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thoughtcrime.securesms",
        "org.zwanoo.android.speedtest",
        "ru.yamaguchi.android",
    )

    fun enabled(settings: Settings): Boolean = !BuildConfig.SIGNET_ACCOUNT && settings.routingPreset == "needed"

    @Suppress("DEPRECATION")
    fun automaticPackages(manager: PackageManager): Set<String> = automaticPackages { name ->
        val info = try {
            manager.getPackageInfo(name, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return@automaticPackages false
        }
        val app = info.applicationInfo ?: return@automaticPackages false
        app.enabled && Process.isApplicationUid(app.uid) && info.sharedUserId == null &&
            manager.getPackagesForUid(app.uid)?.singleOrNull() == name
    }

    fun automaticPackages(isEligible: (String) -> Boolean): Set<String> = catalog.filterTo(mutableSetOf(), isEligible)

    fun selected(settings: Settings, automatic: Set<String>): Set<String> {
        val added = if (settings.appMode == "include") settings.packages else emptySet()
        val excluded = if (settings.appMode == "exclude") settings.packages else emptySet()
        return ((automatic + added - excluded) + settings.neededAppsIncluded) - settings.neededAppsExcluded
    }

    fun withSelection(settings: Settings, before: Set<String>, after: Set<String>): Settings {
        val added = after - before
        val removed = before - after
        return settings.copy(
            neededAppsIncluded = settings.neededAppsIncluded + added - removed,
            neededAppsExcluded = settings.neededAppsExcluded + removed - added
        )
    }

    fun tunnelPackages(
        settings: Settings,
        automatic: Set<String>,
        ownPackage: String,
        isInstalled: (String) -> Boolean
    ): Set<String> = setOf(ownPackage) + selected(settings, automatic).filter(isInstalled)
}
