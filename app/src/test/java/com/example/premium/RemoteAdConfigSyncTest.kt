package com.example.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAdConfigSyncTest {

    @Test
    fun resolveFromMap_appliesLiveFirebaseKeysDirectly() {
        val resolved = RemoteAdConfigSync.resolveFromMap(
            entries = mapOf(
                "Show_ads" to "true",
                "Pub_id" to "ca-app-pub-8212461864193378~6420431439",
                "App_open" to "ca-app-pub-8212461864193378/3046795651",
                "Interstitial" to "ca-app-pub-8212461864193378/2610209201",
                "Native" to "ca-app-pub-8212461864193378/5577004466"
            )
        )

        assertTrue(resolved.showAds)
        assertEquals("ca-app-pub-8212461864193378~6420431439", resolved.pubId)
        assertEquals("ca-app-pub-8212461864193378/3046795651", resolved.appOpenId)
        assertEquals("ca-app-pub-8212461864193378/2610209201", resolved.interstitialId)
        assertEquals("ca-app-pub-8212461864193378/5577004466", resolved.nativeId)
    }

    @Test
    fun resolveFromMap_ignoresRemoteIdsAndLocksHardcodedIds() {
        val resolved = RemoteAdConfigSync.resolveFromMap(
            entries = mapOf(
                "showAds" to "1",
                "pub_id" to "ca-app-pub-1111111111111111~2222222222",
                "app_open_ad_id" to "ca-app-pub-1111111111111111/3333333333",
                "interstitial_ad_id" to "ca-app-pub-1111111111111111/4444444444",
                "native_ad_id" to "ca-app-pub-1111111111111111/5555555555"
            )
        )

        assertTrue(resolved.showAds)
        assertEquals("ca-app-pub-8212461864193378~6420431439", resolved.pubId)
        assertEquals("ca-app-pub-8212461864193378/3046795651", resolved.appOpenId)
        assertEquals("ca-app-pub-8212461864193378/2610209201", resolved.interstitialId)
        assertEquals("ca-app-pub-8212461864193378/5577004466", resolved.nativeId)
    }

    @Test
    fun cleanAndResolve_handlesQuotedColonAndShortSlotFormats() {
        assertEquals(
            "ca-app-pub-8212461864193378/5577004466",
            RemoteAdConfigSync.cleanRemoteValue("Native: \"ca-app-pub-8212461864193378/5577004466\"")
        )
        assertEquals(
            "ca-app-pub-8212461864193378~6420431439",
            RemoteAdConfigSync.normalizePubId("pub-8212461864193378~6420431439")
        )

        val resolved = RemoteAdConfigSync.resolveFromMap(
            entries = mapOf(
                "Show_ads" to "\"true\"",
                "Pub_id" to "pub-8212461864193378~6420431439",
                "App_open" to "/3046795651",
                "Interstitial" to "2610209201",
                "Native" to "Native: 5577004466"
            )
        )

        assertTrue(resolved.showAds)
        assertEquals("ca-app-pub-8212461864193378~6420431439", resolved.pubId)
        assertEquals("ca-app-pub-8212461864193378/3046795651", resolved.appOpenId)
        assertEquals("ca-app-pub-8212461864193378/2610209201", resolved.interstitialId)
        assertEquals("ca-app-pub-8212461864193378/5577004466", resolved.nativeId)
    }

    @Test
    fun resolveFromMap_respectsShowAdsFalseWhileKeepingValidIds() {
        val resolved = RemoteAdConfigSync.resolveFromMap(
            entries = mapOf(
                "Show_ads" to "false",
                "Pub_id" to "ca-app-pub-8212461864193378~6420431439",
                "Native" to "ca-app-pub-8212461864193378/5577004466"
            )
        )

        assertFalse(resolved.showAds)
        assertEquals("ca-app-pub-8212461864193378~6420431439", resolved.pubId)
        assertEquals("ca-app-pub-8212461864193378/5577004466", resolved.nativeId)
        assertFalse(RemoteAdConfigSync.parseShowAdsFlag("0", fallback = true))
        assertFalse(RemoteAdConfigSync.parseShowAdsFlag("off", fallback = true))
    }

    @Test
    fun canShowNativeAdNow_respectsAdsAllowedShowAdsUnitIdAndDismissal() {
        val validId = RemoteAdConfigSync.DEFAULT_NATIVE_ID
        assertTrue(
            RemoteAdConfigSync.canShowNativeAdNow(
                adsAllowed = true,
                showAdsEnabled = true,
                nativeUnitId = validId,
                userDismissed = false
            )
        )
        assertFalse(
            RemoteAdConfigSync.canShowNativeAdNow(
                adsAllowed = false,
                showAdsEnabled = true,
                nativeUnitId = validId,
                userDismissed = false
            )
        )
        assertFalse(
            RemoteAdConfigSync.canShowNativeAdNow(
                adsAllowed = true,
                showAdsEnabled = false,
                nativeUnitId = validId,
                userDismissed = false
            )
        )
        assertFalse(
            RemoteAdConfigSync.canShowNativeAdNow(
                adsAllowed = true,
                showAdsEnabled = true,
                nativeUnitId = null,
                userDismissed = false
            )
        )
        assertFalse(
            RemoteAdConfigSync.canShowNativeAdNow(
                adsAllowed = true,
                showAdsEnabled = true,
                nativeUnitId = validId,
                userDismissed = true
            )
        )
    }

    @Test
    fun isNativeConfigChanged_avoidsSpuriousFirstFetchPulse() {
        val id = RemoteAdConfigSync.DEFAULT_NATIVE_ID
        assertFalse(
            RemoteAdConfigSync.isNativeConfigChanged(
                prevShowAds = true,
                newShowAds = true,
                prevNativeId = id,
                newNativeId = id,
                prevNativeFieldId = id,
                expectedNativeFieldId = id
            )
        )
        assertTrue(
            RemoteAdConfigSync.isNativeConfigChanged(
                prevShowAds = true,
                newShowAds = false,
                prevNativeId = id,
                newNativeId = id,
                prevNativeFieldId = id,
                expectedNativeFieldId = null
            )
        )
        assertTrue(
            RemoteAdConfigSync.isNativeConfigChanged(
                prevShowAds = true,
                newShowAds = true,
                prevNativeId = id,
                newNativeId = id,
                prevNativeFieldId = null,
                expectedNativeFieldId = id
            )
        )
    }
}
