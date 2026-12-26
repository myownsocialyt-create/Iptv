package com.example.premium

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal object RemoteAdConfigSync {
    private const val TAG = "RemoteAdConfigSync"
    private const val AD_CONFIG_PREFS = "hypnotix_remote_ad_config"

    const val KEY_SHOW_ADS = "Show_ads"
    const val KEY_PUB_ID = "Pub_id"
    const val KEY_APP_OPEN = "App_open"
    const val KEY_INTERSTITIAL = "Interstitial"
    const val KEY_NATIVE = "Native"

    const val DEFAULT_PUB_ID = "ca-app-pub-8212461864193378~6420431439"
    const val DEFAULT_APP_OPEN_ID = "ca-app-pub-8212461864193378/3046795651"
    const val DEFAULT_INTERSTITIAL_ID = "ca-app-pub-8212461864193378/2610209201"
    const val DEFAULT_NATIVE_ID = "ca-app-pub-8212461864193378/5577004466"

    private val SHOW_ADS_KEYS = listOf(
        "Show_ads", "show_ads", "Show_Ads", "SHOW_ADS",
        "showAds", "ShowAds", "ads_enabled", "ad_enabled"
    )
    private val PUB_ID_KEYS = listOf(
        "Pub_id", "pub_id", "Pub_Id", "PUB_ID",
        "publisher_id", "Publisher_id", "app_id", "App_id"
    )
    private val APP_OPEN_KEYS = listOf(
        "App_open", "app_open", "App_Open", "APP_OPEN",
        "app_open_ad_id", "appOpen"
    )
    private val INTERSTITIAL_KEYS = listOf(
        "Interstitial", "interstitial", "INTERSTITIAL", "interstitial_ad_id"
    )
    private val NATIVE_KEYS = listOf(
        "Native", "native", "NATIVE", "native_ad_id", "native_ad", "Native_ad"
    )

    private val SLOT_DIGITS_REGEX = Regex("\\d{6,16}")

    internal data class ResolvedAdConfig(
        val showAds: Boolean,
        val pubId: String,
        val appOpenId: String,
        val interstitialId: String,
        val nativeId: String
    ) {
        fun signature(): String = "$showAds|$pubId|$appOpenId|$interstitialId|$nativeId"
    }

    val nativeAdConfigRevision = mutableIntStateOf(0)
    val showAdsEnabledState = mutableStateOf(true)

    @Volatile
    var lastAppliedConfigSignature: String? = null
        private set

    @Volatile
    var lastAppliedPubId: String = DEFAULT_PUB_ID
        private set

    @Volatile
    var lastAppliedNativeId: String = DEFAULT_NATIVE_ID
        private set

    @Volatile
    var lastAppliedShowAds: Boolean = true
        private set

    const val FALLBACK_NATIVE_AD_TAG = "fallback_split_native_ad"
    private const val AD_REAPPEAR_DELAY_MS = 240_000L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val mobileAdsInitRequested = AtomicBoolean(false)
    private val mobileAdsInitWaiters = CopyOnWriteArrayList<CompletableDeferred<Boolean>>()
    @Volatile
    private var mobileAdsInitialized = false

    private fun stripSurroundingQuotes(input: String): String {
        var out = input.trim()
        while (out.length > 2 &&
            ((out.startsWith("\"") && out.endsWith("\"")) ||
                (out.startsWith("'") && out.endsWith("'")))
        ) {
            out = out.substring(1, out.length - 1).trim()
        }
        return out
    }

    internal fun cleanRemoteValue(raw: String?): String {
        if (raw == null) return ""
        var value = stripSurroundingQuotes(raw)
        val colonIdx = value.indexOf(':')
        if (colonIdx >= 0 && colonIdx + 1 < value.length) {
            val afterColon = stripSurroundingQuotes(value.substring(colonIdx + 1))
            if (afterColon.startsWith("ca-app-pub-") ||
                afterColon.startsWith("pub-") ||
                afterColon.startsWith("/") ||
                afterColon.equals("true", ignoreCase = true) ||
                afterColon.equals("false", ignoreCase = true) ||
                afterColon.all { it.isDigit() }
            ) {
                value = afterColon
            }
        }
        return stripSurroundingQuotes(value)
    }

    internal fun parseShowAdsFlag(raw: String?, fallback: Boolean): Boolean {
        val cleaned = cleanRemoteValue(raw).lowercase(Locale.US)
        if (cleaned.isEmpty()) return fallback
        return when (cleaned) {
            "true", "1", "yes", "on", "enabled" -> true
            "false", "0", "no", "off", "disabled" -> false
            else -> fallback
        }
    }

    internal fun normalizePubId(raw: String?, fallback: String = DEFAULT_PUB_ID): String {
        val cleaned = cleanRemoteValue(raw)
        if (cleaned.isEmpty()) return fallback
        if (cleaned.startsWith("pub-") && cleaned.contains("~")) {
            return "ca-app-$cleaned"
        }
        if (cleaned.startsWith("ca-app-pub-") && cleaned.contains("~")) {
            return cleaned
        }
        return fallback
    }

    internal fun extractPubPrefix(pubId: String?): String {
        val normalized = normalizePubId(pubId, "")
        val tildeIdx = normalized.indexOf('~')
        return if (tildeIdx > 0) normalized.substring(0, tildeIdx) else ""
    }

    internal fun resolveAdUnitId(raw: String?, pubPrefix: String, fallback: String): String {
        var cleaned = cleanRemoteValue(raw)
        if (cleaned.isEmpty()) return fallback
        if (cleaned.startsWith("pub-") && cleaned.contains("/")) {
            return "ca-app-$cleaned"
        }
        if (cleaned.startsWith("ca-app-pub-") && cleaned.contains("/")) {
            return cleaned
        }
        if (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1).trim()
        }
        if (SLOT_DIGITS_REGEX.matches(cleaned) && pubPrefix.isNotEmpty()) {
            return "$pubPrefix/$cleaned"
        }
        return fallback
    }

    internal fun firstNonBlank(entries: Map<String, String>, keys: List<String>): String {
        for (key in keys) {
            val v = cleanRemoteValue(entries[key])
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    internal fun resolveFromMap(
        entries: Map<String, String>,
        cachedShowAds: Boolean = true,
        @Suppress("UNUSED_PARAMETER") cachedPubId: String = DEFAULT_PUB_ID,
        @Suppress("UNUSED_PARAMETER") cachedAppOpen: String = DEFAULT_APP_OPEN_ID,
        @Suppress("UNUSED_PARAMETER") cachedInterstitial: String = DEFAULT_INTERSTITIAL_ID,
        @Suppress("UNUSED_PARAMETER") cachedNative: String = DEFAULT_NATIVE_ID
    ): ResolvedAdConfig {
        val showAdsRaw = firstNonBlank(entries, SHOW_ADS_KEYS)
        val showAds = parseShowAdsFlag(showAdsRaw, cachedShowAds)

        return ResolvedAdConfig(
            showAds = showAds,
            pubId = DEFAULT_PUB_ID,
            appOpenId = DEFAULT_APP_OPEN_ID,
            interstitialId = DEFAULT_INTERSTITIAL_ID,
            nativeId = DEFAULT_NATIVE_ID
        )
    }

    fun applyFromJson(context: Context, entries: JSONObject) {
        val map = LinkedHashMap<String, String>()
        val keys = entries.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = entries.optString(k, "")
            if (v.isNotEmpty()) {
                map[k] = v
            }
        }
        applyEntriesMap(context, map)
    }

    fun applyFromFirebaseRemoteConfig(context: Context, frc: FirebaseRemoteConfig) {
        val map = LinkedHashMap<String, String>()
        for (key in SHOW_ADS_KEYS) {
            try {
                val v = frc.getString(key)
                if (v.isNotEmpty()) {
                    map[key] = v
                }
            } catch (_: Throwable) {
            }
        }
        applyEntriesMap(context, map)
    }

    private fun applyEntriesMap(context: Context, entries: Map<String, String>) {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(AD_CONFIG_PREFS, Context.MODE_PRIVATE)
        val cachedShowAds = prefs.getBoolean(KEY_SHOW_ADS, true)

        val resolved = resolveFromMap(
            entries = entries,
            cachedShowAds = cachedShowAds
        )
        applyResolvedConfig(appCtx, prefs, resolved)
    }

    private fun applyResolvedConfig(
        appCtx: Context,
        prefs: SharedPreferences,
        config: ResolvedAdConfig
    ) {
        val sig = config.signature()
        val prevSig = lastAppliedConfigSignature
        val prevPubId = lastAppliedPubId
        val prevNativeId = lastAppliedNativeId
        val prevShowAds = lastAppliedShowAds

        val prevNativeFieldId = readCurrentInStreamNativeId()
        val expectedNativeFieldId = if (config.showAds) config.nativeId else null

        prefs.edit()
            .putBoolean(KEY_SHOW_ADS, config.showAds)
            .putString(KEY_PUB_ID, config.pubId)
            .putString(KEY_APP_OPEN, config.appOpenId)
            .putString(KEY_INTERSTITIAL, config.interstitialId)
            .putString(KEY_NATIVE, config.nativeId)
            .apply()

        updateAppIdMetaDataSync(appCtx, config.pubId)
        syncManagerFieldsSync(config)

        lastAppliedConfigSignature = sig
        lastAppliedPubId = config.pubId
        lastAppliedNativeId = config.nativeId
        lastAppliedShowAds = config.showAds
        mainHandler.post {
            showAdsEnabledState.value = config.showAds
        }

        val shouldNotifyManagers = (prevSig != null && prevSig != sig) || prevNativeFieldId != expectedNativeFieldId
        if (shouldNotifyManagers) {
            try {
                val rcClass = Class.forName("com.example.fcm.HypnotixRemoteAdConfig")
                val applyMethod = rcClass.getMethod(
                    "applyToManagers",
                    Context::class.java,
                    Boolean::class.javaPrimitiveType,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java
                )
                applyMethod.invoke(
                    null,
                    appCtx,
                    config.showAds,
                    config.pubId,
                    config.appOpenId,
                    config.interstitialId,
                    config.nativeId
                )
            } catch (t: Throwable) {
                Log.w(TAG, "HypnotixRemoteAdConfig.applyToManagers invocation failed", t)
            }
        }

        if (config.showAds && prevPubId != config.pubId) {
            mainHandler.post {
                try {
                    MobileAds.initialize(appCtx) {
                        mobileAdsInitialized = true
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "MobileAds re-init after Pub_id change failed", t)
                }
            }
        }

        val nativeChanged = isNativeConfigChanged(
            prevShowAds = prevShowAds,
            newShowAds = config.showAds,
            prevNativeId = prevNativeId,
            newNativeId = config.nativeId,
            prevNativeFieldId = prevNativeFieldId,
            expectedNativeFieldId = expectedNativeFieldId
        )
        if (nativeChanged) {
            mainHandler.post {
                nativeAdConfigRevision.intValue = nativeAdConfigRevision.intValue + 1
            }
        }
    }

    internal fun isNativeConfigChanged(
        prevShowAds: Boolean,
        newShowAds: Boolean,
        prevNativeId: String,
        newNativeId: String,
        prevNativeFieldId: String?,
        expectedNativeFieldId: String?
    ): Boolean {
        return prevShowAds != newShowAds ||
            prevNativeId != newNativeId ||
            prevNativeFieldId != expectedNativeFieldId
    }

    private fun markMobileAdsInitialized(success: Boolean) {
        if (success) {
            mobileAdsInitialized = true
        }
        val waiters = ArrayList(mobileAdsInitWaiters)
        mobileAdsInitWaiters.clear()
        for (waiter in waiters) {
            waiter.complete(success)
        }
    }

    fun ensureMobileAdsInitialized(context: Context) {
        if (mobileAdsInitialized) return
        val appCtx = context.applicationContext ?: context
        if (mobileAdsInitRequested.compareAndSet(false, true)) {
            mainHandler.post {
                try {
                    MobileAds.initialize(appCtx) { initStatus ->
                        Log.d(
                            TAG,
                            "MobileAds initialized with ${initStatus.adapterStatusMap.size} adapters"
                        )
                        markMobileAdsInitialized(true)
                    }
                } catch (t: Throwable) {
                    mobileAdsInitRequested.set(false)
                    Log.w(TAG, "MobileAds.initialize failed", t)
                    markMobileAdsInitialized(false)
                }
            }
        }
    }

    suspend fun awaitMobileAdsInitialized(context: Context, timeoutMs: Long = 2500L): Boolean {
        if (mobileAdsInitialized) return true
        val existingStatus = try {
            MobileAds.getInitializationStatus()
        } catch (_: Throwable) {
            null
        }
        if (existingStatus != null && existingStatus.adapterStatusMap.isNotEmpty()) {
            val coreStatus = existingStatus.adapterStatusMap["com.google.android.gms.ads.MobileAds"]
            val coreReady = coreStatus?.initializationState?.name == "READY"
            val anyReady = existingStatus.adapterStatusMap.values.any {
                it.initializationState.name == "READY"
            }
            if (coreReady || anyReady) {
                markMobileAdsInitialized(true)
                return true
            }
        }
        val waiter = CompletableDeferred<Boolean>()
        mobileAdsInitWaiters.add(waiter)
        ensureMobileAdsInitialized(context)
        if (mobileAdsInitialized) {
            mobileAdsInitWaiters.remove(waiter)
            return true
        }
        val result = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        mobileAdsInitWaiters.remove(waiter)
        return result || mobileAdsInitialized
    }

    fun findFallbackActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity && !current.isFinishing && !current.isDestroyed) {
                return current
            }
            current = current.baseContext
        }
        try {
            val adMgrCls = Class.forName("com.example.ad.AdManager")
            val act = adMgrCls.getField("currentActivity").get(null) as? Activity
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                return act
            }
        } catch (_: Throwable) {
        }
        return try {
            val hooksCls = Class.forName("com.example.premium.PremiumUiHooks")
            val method = hooksCls.getDeclaredMethod("findActiveActivity").apply { isAccessible = true }
            val act = method.invoke(null) as? Activity
            if (act != null && !act.isFinishing && !act.isDestroyed) act else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun updateAppIdMetaDataSync(context: Context, pubId: String) {
        if (!pubId.startsWith("ca-app-pub-") || !pubId.contains("~")) return
        try {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            if (appInfo.metaData == null) {
                appInfo.metaData = Bundle()
            }
            appInfo.metaData.putString("com.google.android.gms.ads.APPLICATION_ID", pubId)
        } catch (t: Throwable) {
            Log.w(TAG, "updateAppIdMetaDataSync failed", t)
        }
    }

    private fun syncManagerFieldsSync(config: ResolvedAdConfig) {
        val appOpen = if (config.showAds) config.appOpenId else null
        val inter = if (config.showAds) config.interstitialId else null
        val nativeId = if (config.showAds) config.nativeId else null
        try {
            val adMgrCls = Class.forName("com.example.ad.AdManager")
            adMgrCls.getField("TEST_APP_OPEN_AD_UNIT_ID").set(null, appOpen)
            adMgrCls.getField("TEST_INTERSTITIAL_AD_UNIT_ID").set(null, inter)
        } catch (_: Throwable) {
        }
        try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            inStreamCls.getField("TEST_INTERSTITIAL_AD_UNIT_ID").set(null, inter)
            inStreamCls.getField("TEST_NATIVE_AD_UNIT_ID").set(null, nativeId)
        } catch (_: Throwable) {
        }
    }

    fun readCurrentInStreamNativeId(): String? {
        return try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            inStreamCls.getField("TEST_NATIVE_AD_UNIT_ID").get(null) as? String
        } catch (_: Throwable) {
            null
        }
    }

    fun isUserDismissedByCloseButton(): Boolean {
        val now = System.currentTimeMillis()
        return try {
            val posterCls = Class.forName("com.example.ad.PosterNativeAdViewKt")
            val hiddenField = posterCls.getDeclaredField("hiddenUntilTimeMs").apply { isAccessible = true }
            val hiddenUntil = hiddenField.getLong(null)
            hiddenUntil > now
        } catch (_: Throwable) {
            false
        }
    }

    fun isUserDismissedOrSuppressed(): Boolean {
        return isUserDismissedByCloseButton()
    }

    internal fun canShowNativeAdNow(
        adsAllowed: Boolean = PremiumManager.isAdsAllowed(),
        showAdsEnabled: Boolean = lastAppliedShowAds,
        nativeUnitId: String? = readCurrentInStreamNativeId(),
        userDismissed: Boolean = isUserDismissedByCloseButton()
    ): Boolean {
        return adsAllowed && showAdsEnabled && !nativeUnitId.isNullOrBlank() && !userDismissed
    }

    @Suppress("UNCHECKED_CAST")
    private fun getPosterAdVisibleState(): MutableState<Boolean>? {
        return try {
            val posterCls = Class.forName("com.example.ad.PosterNativeAdViewKt")
            posterCls.getMethod("getOrCreateAdVisibleState").invoke(null) as? MutableState<Boolean>
        } catch (_: Throwable) {
            null
        }
    }

    fun dismissNativeAdForCooldown() {
        val until = System.currentTimeMillis() + AD_REAPPEAR_DELAY_MS
        try {
            val posterCls = Class.forName("com.example.ad.PosterNativeAdViewKt")
            val hiddenField = posterCls.getDeclaredField("hiddenUntilTimeMs").apply { isAccessible = true }
            hiddenField.setLong(null, until)
        } catch (_: Throwable) {
        }
        try {
            getPosterAdVisibleState()?.value = false
        } catch (_: Throwable) {
        }
    }

    fun consumePreloadedNativeAd(): NativeAd? {
        return try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            val field = inStreamCls.getDeclaredField("preloadedNativeAd").apply { isAccessible = true }
            val ad = field.get(null) as? NativeAd ?: return null
            field.set(null, null)
            ad
        } catch (_: Throwable) {
            null
        }
    }

    private fun triggerInStreamPreload(context: Context) {
        ensureMobileAdsInitialized(context)
        try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            val instance = inStreamCls.getField("INSTANCE").get(null)
            inStreamCls.getMethod("preloadAdMobNativeAd", Context::class.java)
                .invoke(instance, context.applicationContext ?: context)
        } catch (_: Throwable) {
        }
    }

    fun hasVisibleNativeAdView(root: View?, ignoreTag: String? = null): Boolean {
        if (root == null) return false
        if (root is NativeAdView) {
            if (ignoreTag != null && root.tag == ignoreTag) {
                return false
            }
            return root.isShown && root.height > 0 && root.width > 0
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasVisibleNativeAdView(root.getChildAt(i), ignoreTag)) {
                    return true
                }
            }
        }
        return false
    }

    fun hasVisiblePrimaryNativeAdView(root: View?): Boolean {
        return hasVisibleNativeAdView(root, ignoreTag = FALLBACK_NATIVE_AD_TAG)
    }

    suspend fun pulseNativeAdReloadIfAllowed(context: Context) {
        if (!canShowNativeAdNow()) return

        val state = getPosterAdVisibleState() ?: return
        triggerInStreamPreload(context)
        if (!state.value) {
            state.value = true
            return
        }
        try {
            state.value = false
            delay(90L)
        } finally {
            withContext(NonCancellable) {
                if (canShowNativeAdNow()) {
                    state.value = true
                }
            }
        }
    }

    suspend fun recoverSplitNativeAdIfNeeded(
        context: Context,
        rootView: View?,
        forceReloadForRevisionChange: Boolean
    ) {
        if (!PremiumManager.isAdsAllowed()) return

        ensureMobileAdsInitialized(context)

        val currentUnitId = readCurrentInStreamNativeId()
        if (currentUnitId.isNullOrBlank() || currentUnitId.startsWith("ca-app-pub-3940256099942544")) {
            PremiumUiHooks.checkRemoteMinimumVersion(context)
        }

        // Immediately restore if globalAdVisibleState was stranded at false without a user X-dismissal.
        if (canShowNativeAdNow()) {
            val state = getPosterAdVisibleState()
            if (state != null && !state.value) {
                triggerInStreamPreload(context)
                state.value = true
            }
        }

        if (forceReloadForRevisionChange) {
            delay(150L)
            if (canShowNativeAdNow() && !hasVisibleNativeAdView(rootView)) {
                pulseNativeAdReloadIfAllowed(context)
            }
        }

        // Give the initial request and mediation waterfall enough time before retrying.
        val retryDelaysMs = longArrayOf(12000L, 26000L, 45000L)
        for (waitMs in retryDelaysMs) {
            delay(waitMs)
            if (!PremiumManager.isAdsAllowed() || !lastAppliedShowAds) return
            if (hasVisibleNativeAdView(rootView)) return
            if (isUserDismissedByCloseButton()) continue
            if (readCurrentInStreamNativeId().isNullOrBlank()) {
                PremiumUiHooks.checkRemoteMinimumVersion(context)
                continue
            }
            triggerInStreamPreload(context)
            val state = getPosterAdVisibleState()
            if (state != null && !state.value) {
                state.value = true
            }
        }
    }
}
