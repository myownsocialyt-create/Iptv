package com.example.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStoreUpdatePromptTest {
    private val dayMs = 24L * 60L * 60L * 1000L
    private val fifteenDaysMs = 15L * dayMs

    @Test
    fun latestVersionNeverPrompts() {
        val now = 1_700_000_000_000L
        assertFalse(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                availableVersionCode = 6,
                lastShownAtMs = 0L,
                lastShownVersionCode = 0,
                nowMs = now
            )
        )
        assertFalse(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 7L,
                availableVersionCode = 6,
                lastShownAtMs = 0L,
                lastShownVersionCode = 0,
                nowMs = now
            )
        )
    }

    @Test
    fun firstUpdateAvailablePromptsImmediately() {
        val now = 1_700_000_000_000L
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                availableVersionCode = 7,
                lastShownAtMs = 0L,
                lastShownVersionCode = 0,
                nowMs = now
            )
        )
    }

    @Test
    fun repeatsStrictlyAfter15Days() {
        val t0 = 1_700_000_000_000L
        assertFalse(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                availableVersionCode = 7,
                lastShownAtMs = t0,
                lastShownVersionCode = 7,
                nowMs = t0 + 14L * dayMs + (23L * 60L * 60L * 1000L)
            )
        )
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                availableVersionCode = 7,
                lastShownAtMs = t0,
                lastShownVersionCode = 7,
                nowMs = t0 + fifteenDaysMs
            )
        )
    }

    @Test
    fun newerPlayStoreReleaseBypasses15DayCooldownImmediately() {
        val t0 = 1_700_000_000_000L
        // User stayed on v6 and dismissed v7 yesterday; today v8 publishes on Play Store -> must prompt immediately
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                currentVersionName = "1.2.0",
                availableVersionCode = 8,
                availableVersionName = "",
                lastShownAtMs = t0,
                lastShownVersionCode = 7,
                lastShownVersionName = "",
                nowMs = t0 + dayMs
            )
        )
    }

    @Test
    fun newerSemanticVersionNameBypasses15DayCooldownImmediately() {
        val t0 = 1_700_000_000_000L
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 8L,
                currentVersionName = "1.3.0",
                availableVersionCode = 0,
                availableVersionName = "1.5.0",
                lastShownAtMs = t0,
                lastShownVersionCode = 0,
                lastShownVersionName = "1.4.0",
                nowMs = t0 + 2L * dayMs
            )
        )
        // Same semantic version remains throttled for 15 days
        assertFalse(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 8L,
                currentVersionName = "1.3.0",
                availableVersionCode = 0,
                availableVersionName = "1.4.0",
                lastShownAtMs = t0,
                lastShownVersionCode = 0,
                lastShownVersionName = "1.4.0",
                nowMs = t0 + 2L * dayMs
            )
        )
    }

    @Test
    fun afterUserUpdatesFutureReleasePromptsImmediately() {
        val t0 = 1_700_000_000_000L
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 7L,
                availableVersionCode = 8,
                lastShownAtMs = t0,
                lastShownVersionCode = 7,
                nowMs = t0 + 2L * dayMs
            )
        )
        assertTrue(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 9L,
                currentVersionName = "1.4.0",
                availableVersionCode = 0,
                availableVersionName = "1.5.0",
                lastShownAtMs = t0,
                lastShownVersionCode = 0,
                lastShownVersionName = "1.4.0",
                nowMs = t0 + 2L * dayMs
            )
        )
    }

    @Test
    fun backwardClockDoesNotSpam() {
        val t0 = 1_700_000_000_000L
        assertFalse(
            PlayStoreUpdatePrompt.shouldShowPromptNow(
                currentVersionCode = 6L,
                availableVersionCode = 7,
                lastShownAtMs = t0,
                lastShownVersionCode = 7,
                nowMs = t0 - dayMs
            )
        )
    }

    @Test
    fun semanticVersionComparisonHandlesEdgeCases() {
        assertTrue(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", "1.3.1"))
        assertTrue(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", "1.4.0"))
        assertTrue(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", "1.10.0"))
        assertTrue(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3", "1.3.1"))
        assertFalse(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", "1.3.0"))
        assertFalse(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.1", "1.3.0"))
        assertFalse(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.4.0", "1.3.9"))
        assertFalse(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", ""))
        assertFalse(PlayStoreUpdatePrompt.isSemanticVersionOlder("1.3.0", "Varies with device"))
    }

    @Test
    fun extractPlayStoreVersionFromHtmlParsesLiveStructureAndRejectsNoise() {
        val realLikeHtml = """
            <html><body>
            <svg><path d="M18 16.08c-.76 0-1.44.3-1.96.77 1.35-1.36"/></svg>
            <script>AF_initDataCallback({key: 'ds:3', hash: '1', data:[[["com.other.app"],"141":[[["9.9.9"]],[[[34]]]]]], sideChannel: {}});</script>
            <script>AF_initDataCallback({key: 'ds:5', hash: '4', data:[null,[null,null,null,"com.hypnotix.iptv",null],"141":[[["1.4.0"]],[[[36]],[[[26,"8.0"]]]]],"145":[null]], sideChannel: {}});</script>
            </body></html>
        """.trimIndent()
        assertEquals(
            "1.4.0",
            PlayStoreUpdatePrompt.extractPlayStoreVersionFromHtml(realLikeHtml, "com.hypnotix.iptv")
        )

        val positionalTupleHtml = """
            <script>AF_initDataCallback({key: 'ds:5', hash: '4', data:["com.hypnotix.iptv",[[["2.0.1"]],[[[36]],[[[26,"8.0"]]]]]], sideChannel: {}});</script>
        """.trimIndent()
        assertEquals(
            "2.0.1",
            PlayStoreUpdatePrompt.extractPlayStoreVersionFromHtml(positionalTupleHtml, "com.hypnotix.iptv")
        )

        val wrongPkgHtml = """
            <script>AF_initDataCallback({key: 'ds:5', hash: '4', data:["com.other.app","141":[[["9.9.9"]],[[[36]]]]], sideChannel: {}});</script>
        """.trimIndent()
        assertNull(
            PlayStoreUpdatePrompt.extractPlayStoreVersionFromHtml(wrongPkgHtml, "com.hypnotix.iptv")
        )
    }

    @Test
    fun manualUpdateCheckHandlesUpToDateUpdateAndOffline() {
        val upToDateBothSame = PlayStoreUpdatePrompt.evaluateManualUpdateResult(
            installedVersionCode = 8L,
            installedVersionName = "1.3.0",
            playCoreAvailableCode = 8,
            playCoreUpdateAvailable = false,
            playCoreQuerySucceeded = true,
            playStoreLiveVersion = "1.3.0"
        )
        assertTrue(upToDateBothSame is PlayStoreUpdatePrompt.ManualCheckResult.UpToDate)
        assertEquals("1.3.0", (upToDateBothSame as PlayStoreUpdatePrompt.ManualCheckResult.UpToDate).installedVersion)

        val liveWebNewerWhenPlayCoreStale = PlayStoreUpdatePrompt.evaluateManualUpdateResult(
            installedVersionCode = 8L,
            installedVersionName = "1.3.0",
            playCoreAvailableCode = 8,
            playCoreUpdateAvailable = false,
            playCoreQuerySucceeded = true,
            playStoreLiveVersion = "1.4.0"
        )
        assertTrue(liveWebNewerWhenPlayCoreStale is PlayStoreUpdatePrompt.ManualCheckResult.UpdateAvailable)
        val availWeb = liveWebNewerWhenPlayCoreStale as PlayStoreUpdatePrompt.ManualCheckResult.UpdateAvailable
        assertEquals("1.4.0", availWeb.availableVersionName)
        assertEquals("1.3.0", availWeb.installedVersion)

        val playCoreNewerWhenWebVaries = PlayStoreUpdatePrompt.evaluateManualUpdateResult(
            installedVersionCode = 8L,
            installedVersionName = "1.3.0",
            playCoreAvailableCode = 9,
            playCoreUpdateAvailable = true,
            playCoreQuerySucceeded = true,
            playStoreLiveVersion = ""
        )
        assertTrue(playCoreNewerWhenWebVaries is PlayStoreUpdatePrompt.ManualCheckResult.UpdateAvailable)
        val availCore = playCoreNewerWhenWebVaries as PlayStoreUpdatePrompt.ManualCheckResult.UpdateAvailable
        assertEquals(9, availCore.availableVersionCode)
        assertEquals("", availCore.availableVersionName)

        val offline = PlayStoreUpdatePrompt.evaluateManualUpdateResult(
            installedVersionCode = 8L,
            installedVersionName = "1.3.0",
            playCoreAvailableCode = null,
            playCoreUpdateAvailable = false,
            playCoreQuerySucceeded = false,
            playStoreLiveVersion = null
        )
        assertTrue(offline is PlayStoreUpdatePrompt.ManualCheckResult.CheckFailed)
    }

    @Test
    fun translatorNormalizesSettingsAndDrawerVersionToCurrentVersion() {
        assertEquals("1.4.0", AppUiTranslator.resolveRuntimeVersionName(null))
        assertEquals("Version 1.4.0 • Hypnotix IPTV", AppUiTranslator.normalizeAppVersionText("Version 1.1.0 • Hypnotix IPTV", "1.4.0"))
        assertEquals("वर्ज़न 1.4.0 • Hypnotix IPTV", AppUiTranslator.normalizeAppVersionText("वर्ज़न 1.1.0 • Hypnotix IPTV", "1.4.0"))
        assertEquals("v1.4.0", AppUiTranslator.normalizeAppVersionText("v1.1.0", "1.4.0"))
        assertEquals("v1.4.0 • Hypnotix by DataShield", AppUiTranslator.normalizeAppVersionText("v1.1.0 • Hypnotix by DataShield", "1.4.0"))
        assertEquals("Version 1.4.0 • Hypnotix IPTV", AppUiTranslator.translateDexText("Version 1.1.0 • Hypnotix IPTV"))
    }
}
