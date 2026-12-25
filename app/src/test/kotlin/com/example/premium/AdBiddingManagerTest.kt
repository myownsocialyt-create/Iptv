package com.example.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBiddingManagerTest {

    @Test
    fun mapPartnerDisplayName_recognizesAllBundledBiddingPartners() {
        assertEquals(
            "Google AdMob",
            AdBiddingManager.mapPartnerDisplayName("com.google.android.gms.ads.MobileAds")
        )
        assertEquals(
            "Meta Audience Network",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.facebook.FacebookMediationAdapter")
        )
        assertEquals(
            "AppLovin",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.applovin.AppLovinMediationAdapter")
        )
        assertEquals(
            "Liftoff / Vungle",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.vungle.VungleMediationAdapter")
        )
        assertEquals(
            "Unity Ads",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.unity.UnityMediationAdapter")
        )
        assertEquals(
            "InMobi",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.inmobi.InMobiMediationAdapter")
        )
        assertEquals(
            "DT Exchange",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.fyber.FyberMediationAdapter")
        )
        assertEquals(
            "ironSource",
            AdBiddingManager.mapPartnerDisplayName("com.google.ads.mediation.ironsource.IronSourceMediationAdapter")
        )
    }

    @Test
    fun initialSnapshot_allowsAdsByDefaultBeforeConsentUpdate() {
        val snapshot = AdBiddingManager.BiddingStatusSnapshot()
        assertTrue(snapshot.canRequestAds)
        assertEquals(0, snapshot.totalAdapters)
        assertEquals(0, snapshot.readyAdapters)
    }
}
