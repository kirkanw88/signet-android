package com.signet.client.data

import com.signet.core.ProbeMode
import org.junit.Assert.*
import org.junit.Test

class NeededAppsTest {
    private val chrome = "com.android.chrome"
    private val telegram = "org.telegram.messenger"
    private val webApk = "org.chromium.webapk.a0484972e79ab952b_v2"
    private val signet = "com.signet.client.external"

    @Test fun onlyInstalledEligibleCatalogEntriesAreAutomaticallySelected() {
        val installed = setOf(chrome, "com.google.android.networkstack", "com.google.android.ims", webApk)
        assertEquals(setOf(chrome), NeededApps.automaticPackages(installed::contains))
    }

    @Test fun manualChoicesTakePriorityOverCatalogAndLegacyRules() {
        val settings = Settings(appMode = "exclude", packages = setOf(telegram))
        val defaults = setOf(chrome, telegram)
        val before = NeededApps.selected(settings, defaults)
        assertEquals(setOf(chrome), before)
        val updated = NeededApps.withSelection(settings, before, setOf(telegram, webApk))
        assertEquals(setOf(telegram, webApk), NeededApps.selected(updated, defaults))
        assertEquals(setOf(chrome), updated.neededAppsExcluded)
        assertEquals(settings.packages, updated.packages)
    }

    @Test fun missingManualPackagesNeverCauseAFullTunnel() {
        val settings = Settings(appMode = "include", packages = setOf(telegram), neededAppsIncluded = setOf(webApk))
        assertEquals(setOf(signet), NeededApps.tunnelPackages(settings, emptySet(), signet) { false })
        assertEquals(setOf(signet, webApk), NeededApps.tunnelPackages(settings, emptySet(), signet) { it == webApk })
    }

    @Test fun universalPingUsesSavedOptionsAndRejectsDirectHttpsAsALatencyCheck() {
        val defaults = Settings().effectiveProbes()
        assertEquals(ProbeMode.XRAY, defaults.mode)
        assertEquals("https://www.gstatic.com/generate_204", defaults.url)
        val saved = defaults.copy(mode = ProbeMode.TCP, url = "https://example.com/check", attempts = 2)
        assertEquals(saved, Settings(probes = saved).effectiveProbes())
        assertEquals(saved.copy(mode = ProbeMode.XRAY), Settings(probes = saved.copy(mode = ProbeMode.HTTPS)).effectiveProbes())
    }
}
