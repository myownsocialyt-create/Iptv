package com.example.premium

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MediaAspectRatio
import com.google.android.gms.ads.VideoOptions
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.nativead.NativeAdView
import java.util.WeakHashMap
import kotlinx.coroutines.delay

private val boundNativeAds = WeakHashMap<NativeAdView, NativeAd>()

@Composable
internal fun SplitNativeAdFallbackSlot(
    context: Context,
    rootView: View?,
    channelKey: String,
    adConfigRevision: Int,
    modifier: Modifier = Modifier
) {
    val adsAllowed = PremiumManager.isAdsAllowed()
    val showAdsEnabled by RemoteAdConfigSync.showAdsEnabledState
    val effectiveShowAds = showAdsEnabled && RemoteAdConfigSync.lastAppliedShowAds
    val biddingStatus by AdBiddingManager.status.collectAsState()
    val canRequestAdsByConsent = biddingStatus.canRequestAds
    // TEMP DEBUG: start
    val isDebuggable = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    var adStatus by remember { mutableStateOf("") }
    if (!adsAllowed) {
        LaunchedEffect(Unit) { adStatus = "premium (ads off)" }
        DebugAdStatusLine(isDebuggable, "premium (ads off)")
        return
    }
    if (!effectiveShowAds) {
        LaunchedEffect(Unit) { adStatus = "Show_ads=false" }
        DebugAdStatusLine(isDebuggable, "Show_ads=false")
        return
    }
    // TEMP DEBUG: end

    var fallbackAd by remember { mutableStateOf<NativeAd?>(null) }
    var isVisible by remember { mutableStateOf(false) }
    var retryKey by remember { mutableIntStateOf(0) }
    var manualReloadRequested by remember { mutableStateOf(false) }
    var requestGen by remember { mutableIntStateOf(0) }
    var activeRequestGen by remember { mutableIntStateOf(0) }
    var lastRequestStartedAtMs by remember { mutableStateOf(0L) }
    var awaitingSdkInit by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            fallbackAd?.destroy()
            fallbackAd = null
        }
    }

    // Load immediately if no primary PosterNativeAdView is visible, reusing preloaded inventory first.
    LaunchedEffect(channelKey, adConfigRevision, retryKey, adsAllowed, effectiveShowAds, canRequestAdsByConsent) {
        if (!canRequestAdsByConsent) {
            fallbackAd?.destroy()
            fallbackAd = null
            isVisible = false
            activeRequestGen = 0
            return@LaunchedEffect
        }
        if (!adsAllowed || !effectiveShowAds || RemoteAdConfigSync.isUserDismissedByCloseButton()) {
            // TEMP DEBUG: start
            adStatus = when {
                !adsAllowed -> "premium (ads off)"
                !effectiveShowAds -> "Show_ads=false"
                else -> "dismissed ${dismissedSecondsLeft()}s left"
            }
            // TEMP DEBUG: end
            fallbackAd?.destroy()
            fallbackAd = null
            isVisible = false
            activeRequestGen = 0
            return@LaunchedEffect
        }

        if (RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
            adStatus = "primary ad visible" // TEMP DEBUG
            fallbackAd?.destroy()
            fallbackAd = null
            isVisible = false
            activeRequestGen = 0
            return@LaunchedEffect
        }

        val skipGrace = manualReloadRequested
        manualReloadRequested = false

        // 1. Reuse any already-preloaded ad from InStreamAdManager instantly.
        if (fallbackAd == null && !skipGrace) {
            val preloadedNow = RemoteAdConfigSync.consumePreloadedNativeAd()
            if (preloadedNow != null) {
                fallbackAd?.destroy()
                fallbackAd = preloadedNow
                isVisible = true
                activeRequestGen = 0
                adStatus = "loaded" // TEMP DEBUG
                Log.d("SplitNativeAdFallback", "Displayed preloaded native ad immediately: ${preloadedNow.headline}")
                return@LaunchedEffect
            }
        }

        // 2. Short grace window so the primary PosterNativeAdView gets first chance if fast.
        if (retryKey == 0 && fallbackAd == null && !skipGrace) {
            delay(600L)
            if (RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
                adStatus = "primary ad visible" // TEMP DEBUG
                fallbackAd?.destroy()
                fallbackAd = null
                isVisible = false
                return@LaunchedEffect
            }
            if (RemoteAdConfigSync.isUserDismissedByCloseButton()) {
                adStatus = "dismissed ${dismissedSecondsLeft()}s left" // TEMP DEBUG
                return@LaunchedEffect
            }
            val preloadedAfterGrace = RemoteAdConfigSync.consumePreloadedNativeAd()
            if (preloadedAfterGrace != null) {
                fallbackAd?.destroy()
                fallbackAd = preloadedAfterGrace
                isVisible = true
                activeRequestGen = 0
                adStatus = "loaded" // TEMP DEBUG
                Log.d("SplitNativeAdFallback", "Displayed preloaded native ad after grace: ${preloadedAfterGrace.headline}")
                return@LaunchedEffect
            }
        }

        if (fallbackAd != null || RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
            // TEMP DEBUG: start
            if (RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
                adStatus = "primary ad visible"
            }
            // TEMP DEBUG: end
            return@LaunchedEffect
        }

        // Avoid overlapping requests unless the previous one timed out (> 15s) or user tapped reload.
        val nowMs = System.currentTimeMillis()
        if (!skipGrace && activeRequestGen != 0 && (nowMs - lastRequestStartedAtMs) < 15_000L) {
            return@LaunchedEffect
        }

        // 3. Ensure MobileAds has completed core initialization before requesting.
        awaitingSdkInit = true
        val sdkReady = try {
            RemoteAdConfigSync.awaitMobileAdsInitialized(context, timeoutMs = 2500L)
        } finally {
            awaitingSdkInit = false
        }
        if (!sdkReady) {
            Log.w("SplitNativeAdFallback", "MobileAds init timed out; attempting native load anyway")
        }

        if (!PremiumManager.isAdsAllowed() ||
            !RemoteAdConfigSync.lastAppliedShowAds ||
            RemoteAdConfigSync.isUserDismissedByCloseButton() ||
            RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView) ||
            fallbackAd != null
        ) {
            // TEMP DEBUG: start
            adStatus = when {
                !PremiumManager.isAdsAllowed() -> "premium (ads off)"
                !RemoteAdConfigSync.lastAppliedShowAds -> "Show_ads=false"
                RemoteAdConfigSync.isUserDismissedByCloseButton() -> "dismissed ${dismissedSecondsLeft()}s left"
                RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView) -> "primary ad visible"
                else -> adStatus
            }
            // TEMP DEBUG: end
            return@LaunchedEffect
        }

        // One more quick check of preloaded inventory after SDK init.
        val preloadedAfterInit = RemoteAdConfigSync.consumePreloadedNativeAd()
        if (preloadedAfterInit != null) {
            fallbackAd?.destroy()
            fallbackAd = preloadedAfterInit
            isVisible = true
            activeRequestGen = 0
            adStatus = "loaded" // TEMP DEBUG
            Log.d("SplitNativeAdFallback", "Displayed preloaded native ad after SDK init: ${preloadedAfterInit.headline}")
            return@LaunchedEffect
        }

        val unitId = RemoteAdConfigSync.readCurrentInStreamNativeId()
            ?.takeIf { it.isNotBlank() }
            ?: RemoteAdConfigSync.DEFAULT_NATIVE_ID

        val loaderContext = RemoteAdConfigSync.findFallbackActivity(context)
            ?: context.applicationContext
            ?: context

        val myGen = requestGen + 1
        requestGen = myGen
        activeRequestGen = myGen
        lastRequestStartedAtMs = System.currentTimeMillis()
        adStatus = "loading unit ...${unitId.takeLast(6)}" // TEMP DEBUG

        try {
            val videoOptions = VideoOptions.Builder()
                .setStartMuted(true)
                .build()
            val nativeOptions = NativeAdOptions.Builder()
                .setVideoOptions(videoOptions)
                .setMediaAspectRatio(MediaAspectRatio.ANY)
                .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                .build()

            Log.d("SplitNativeAdFallback", "Requesting native ad (gen=$myGen, unit=$unitId)")
            val adLoader = AdLoader.Builder(loaderContext, unitId)
                .forNativeAd { loadedAd ->
                    if (activeRequestGen == myGen) {
                        activeRequestGen = 0
                    }
                    if (myGen != requestGen ||
                        RemoteAdConfigSync.isUserDismissedByCloseButton() ||
                        !RemoteAdConfigSync.lastAppliedShowAds ||
                        !PremiumManager.isAdsAllowed() ||
                        RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)
                    ) {
                        // TEMP DEBUG: start
                        if (myGen == requestGen) {
                            adStatus = when {
                                !PremiumManager.isAdsAllowed() -> "premium (ads off)"
                                !RemoteAdConfigSync.lastAppliedShowAds -> "Show_ads=false"
                                RemoteAdConfigSync.isUserDismissedByCloseButton() -> "dismissed ${dismissedSecondsLeft()}s left"
                                RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView) -> "primary ad visible"
                                else -> adStatus
                            }
                        }
                        // TEMP DEBUG: end
                        loadedAd.destroy()
                        return@forNativeAd
                    }
                    fallbackAd?.destroy()
                    fallbackAd = loadedAd
                    isVisible = true
                    adStatus = "loaded" // TEMP DEBUG
                    AdBiddingManager.recordWinningAdapter(loadedAd.responseInfo)
                    Log.d(
                        "SplitNativeAdFallback",
                        "Native ad loaded (gen=$myGen, adapter=${loadedAd.responseInfo?.mediationAdapterClassName}): ${loadedAd.headline}"
                    )
                }
                .withAdListener(object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        if (activeRequestGen == myGen) {
                            activeRequestGen = 0
                        }
                        // TEMP DEBUG: start
                        if (myGen == requestGen) {
                            adStatus = "failed code=${error.code} ${error.message}"
                        }
                        // TEMP DEBUG: end
                        Log.w(
                            "SplitNativeAdFallback",
                            "Native ad failed (gen=$myGen, code=${error.code}, domain=${error.domain}): ${error.message}"
                        )
                    }
                })
                .withNativeAdOptions(nativeOptions)
                .build()

            adLoader.loadAd(AdRequest.Builder().build())
        } catch (t: Throwable) {
            if (activeRequestGen == myGen) {
                activeRequestGen = 0
            }
            // TEMP DEBUG: start
            if (myGen == requestGen) {
                adStatus = "failed code=-1 ${t.message ?: t.javaClass.simpleName}"
            }
            // TEMP DEBUG: end
            Log.e("SplitNativeAdFallback", "Error loading fallback native ad (gen=$myGen)", t)
        }
    }

    // Retry cleanly with sensible backoff while no ad is visible, without cancelling active init/requests.
    LaunchedEffect(channelKey, adConfigRevision, adsAllowed, effectiveShowAds) {
        val backoffMs = longArrayOf(6000L, 14000L, 28000L, 45000L)
        for (waitMs in backoffMs) {
            delay(waitMs)
            if (!adsAllowed || !RemoteAdConfigSync.lastAppliedShowAds) return@LaunchedEffect
            if (RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
                adStatus = "primary ad visible" // TEMP DEBUG
                fallbackAd?.destroy()
                fallbackAd = null
                isVisible = false
                activeRequestGen = 0
                return@LaunchedEffect
            }
            if (fallbackAd != null && isVisible) return@LaunchedEffect
            if (RemoteAdConfigSync.isUserDismissedByCloseButton()) {
                adStatus = "dismissed ${dismissedSecondsLeft()}s left" // TEMP DEBUG
                continue
            }
            if (awaitingSdkInit) continue
            if (activeRequestGen != 0 && (System.currentTimeMillis() - lastRequestStartedAtMs) < 15_000L) {
                continue
            }
            retryKey += 1
        }
    }

    // Never display both primary and fallback cards simultaneously.
    LaunchedEffect(fallbackAd, isVisible) {
        if (fallbackAd == null || !isVisible) return@LaunchedEffect
        while (fallbackAd != null && isVisible) {
            delay(1500L)
            if (RemoteAdConfigSync.hasVisiblePrimaryNativeAdView(rootView)) {
                adStatus = "primary ad visible" // TEMP DEBUG
                fallbackAd?.destroy()
                fallbackAd = null
                isVisible = false
                break
            }
        }
    }

    val hasRenderableContent = fallbackAd?.let { ad ->
        hasRealNativeMedia(ad) || !ad.headline.isNullOrBlank() || ad.icon?.drawable != null
    } == true

    AnimatedVisibility(
        visible = isVisible && hasRenderableContent && !RemoteAdConfigSync.isUserDismissedByCloseButton(),
        modifier = modifier,
        enter = fadeIn() + slideInVertically(),
        exit = fadeOut() + slideOutVertically()
    ) {
        val currentAd = fallbackAd ?: return@AnimatedVisibility
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("split_screen_native_ad_card"),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                AndroidView(
                    factory = { ctx -> createMatchingNativeAdView(ctx) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    update = { adView -> populateMatchingNativeAdView(currentAd, adView) }
                )

                Row(
                    modifier = Modifier.align(Alignment.TopEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            fallbackAd?.destroy()
                            fallbackAd = null
                            isVisible = false
                            activeRequestGen = 0
                            manualReloadRequested = true
                            retryKey += 1
                        },
                        modifier = Modifier.testTag("ad_reload_button")
                    ) {
                        Surface(
                            modifier = Modifier.size(26.dp),
                            shape = CircleShape,
                            color = Color(0xB3000000)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = AppUiTranslator.t("Reload Ad"),
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            RemoteAdConfigSync.dismissNativeAdForCooldown()
                            adStatus = "dismissed ${dismissedSecondsLeft()}s left" // TEMP DEBUG
                            fallbackAd?.destroy()
                            fallbackAd = null
                            isVisible = false
                            activeRequestGen = 0
                        },
                        modifier = Modifier.testTag("ad_cut_close_button")
                    ) {
                        Surface(
                            modifier = Modifier.size(26.dp),
                            shape = CircleShape,
                            color = Color(0xB3000000)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = AppUiTranslator.t("Close Ad"),
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    DebugAdStatusLine(isDebuggable, adStatus) // TEMP DEBUG
}

// TEMP DEBUG: start
@Composable
private fun DebugAdStatusLine(isDebuggable: Boolean, adStatus: String) {
    if (!isDebuggable || adStatus.isEmpty()) return
    Text(
        text = adStatus,
        color = Color.Gray,
        fontSize = 10.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .testTag("split_native_ad_debug_status")
    )
}

private fun dismissedSecondsLeft(): Long {
    val now = System.currentTimeMillis()
    return try {
        val posterCls = Class.forName("com.example.ad.PosterNativeAdViewKt")
        val hiddenField = posterCls.getDeclaredField("hiddenUntilTimeMs").apply { isAccessible = true }
        val remainingMs = hiddenField.getLong(null) - now
        if (remainingMs > 0L) (remainingMs + 999L) / 1000L else 0L
    } catch (_: Throwable) {
        0L
    }
}
// TEMP DEBUG: end

private fun dpToPx(context: Context, dp: Int): Int {
    return (dp * context.resources.displayMetrics.density).toInt()
}

private fun createMatchingNativeAdView(context: Context): NativeAdView {
    val adView = NativeAdView(context).apply {
        tag = RemoteAdConfigSync.FALLBACK_NATIVE_AD_TAG
    }
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    val headerRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    val iconView = ImageView(context).apply {
        id = View.generateViewId()
        layoutParams = LinearLayout.LayoutParams(dpToPx(context, 44), dpToPx(context, 44)).apply {
            setMargins(0, 0, dpToPx(context, 10), 0)
        }
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    adView.iconView = iconView
    headerRow.addView(iconView)

    val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    val headlineRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val badge = TextView(context).apply {
        text = "Ad"
        textSize = 9.5f
        setTextColor(AndroidColor.WHITE)
        setBackgroundColor(AndroidColor.parseColor("#E50914"))
        setPadding(dpToPx(context, 4), dpToPx(context, 1), dpToPx(context, 4), dpToPx(context, 1))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, dpToPx(context, 6), 0)
        }
    }
    headlineRow.addView(badge)

    val headlineView = TextView(context).apply {
        id = View.generateViewId()
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(AndroidColor.parseColor("#0F172A"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    adView.headlineView = headlineView
    headlineRow.addView(headlineView)
    textCol.addView(headlineRow)

    val bodyView = TextView(context).apply {
        id = View.generateViewId()
        textSize = 11.5f
        setTextColor(AndroidColor.parseColor("#64748B"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dpToPx(context, 2), 0, 0)
    }
    adView.bodyView = bodyView
    textCol.addView(bodyView)
    headerRow.addView(textCol)

    val ctaButton = Button(context).apply {
        id = View.generateViewId()
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(AndroidColor.WHITE)
        setBackgroundColor(AndroidColor.parseColor("#E50914"))
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        setPadding(dpToPx(context, 10), 0, dpToPx(context, 10), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dpToPx(context, 34)
        ).apply {
            setMargins(dpToPx(context, 6), 0, dpToPx(context, 86), 0)
        }
    }
    adView.callToActionView = ctaButton
    headerRow.addView(ctaButton)
    root.addView(headerRow)

    val mediaView = MediaView(context).apply {
        id = View.generateViewId()
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dpToPx(context, 120)
        ).apply {
            setMargins(0, dpToPx(context, 8), 0, 0)
        }
    }
    adView.mediaView = mediaView
    root.addView(mediaView)

    adView.addView(root)
    return adView
}

private fun populateMatchingNativeAdView(nativeAd: NativeAd, adView: NativeAdView) {
    if (boundNativeAds[adView] === nativeAd) return
    boundNativeAds[adView] = nativeAd

    (adView.headlineView as? TextView)?.text = nativeAd.headline

    val bodyView = adView.bodyView as? TextView
    val bodyText = nativeAd.body ?: nativeAd.advertiser
    if (!bodyText.isNullOrBlank()) {
        bodyView?.text = bodyText
        bodyView?.visibility = View.VISIBLE
    } else {
        bodyView?.visibility = View.GONE
    }

    val ctaView = adView.callToActionView as? Button
    val ctaText = nativeAd.callToAction
    ctaView?.text = if (!ctaText.isNullOrBlank()) ctaText else "Open"
    ctaView?.visibility = View.VISIBLE

    val iconView = adView.iconView as? ImageView
    val iconDrawable = nativeAd.icon?.drawable
    if (iconDrawable != null) {
        iconView?.setImageDrawable(iconDrawable)
        iconView?.visibility = View.VISIBLE
    } else {
        iconView?.visibility = View.GONE
    }

    val mediaView = adView.mediaView
    val mediaContent = nativeAd.mediaContent
    if (mediaContent != null && hasRealNativeMedia(nativeAd)) {
        mediaView?.setMediaContent(mediaContent)
        mediaView?.visibility = View.VISIBLE
    } else {
        mediaView?.visibility = View.GONE
    }

    adView.setNativeAd(nativeAd)
}

private fun hasRealNativeMedia(ad: NativeAd): Boolean {
    val mc = ad.mediaContent ?: return false
    return mc.hasVideoContent() || mc.mainImage != null || mc.aspectRatio > 0f
}
