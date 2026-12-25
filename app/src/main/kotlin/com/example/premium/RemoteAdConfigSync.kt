package com.example.premium

import android.content.Context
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
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import java.util.Locale
import kotlinx.coroutines.delay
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

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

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
        cachedPubId: String = DEFAULT_PUB_ID,
        cachedAppOpen: String = DEFAULT_APP_OPEN_ID,
        cachedInterstitial: String = DEFAULT_INTERSTITIAL_ID,
        cachedNative: String = DEFAULT_NATIVE_ID
    ): ResolvedAdConfig {
        val showAdsRaw = firstNonBlank(entries, SHOW_ADS_KEYS)
        val showAds = parseShowAdsFlag(showAdsRaw, cachedShowAds)

        val pubRaw = firstNonBlank(entries, PUB_ID_KEYS)
        val resolvedPubId = normalizePubId(pubRaw, cachedPubId.ifBlank { DEFAULT_PUB_ID })
        val pubPrefix = extractPubPrefix(resolvedPubId)

        val resolvedAppOpen = resolveAdUnitId(
            firstNonBlank(entries, APP_OPEN_KEYS),
            pubPrefix,
            cachedAppOpen.ifBlank { DEFAULT_APP_OPEN_ID }
        )
        val resolvedInterstitial = resolveAdUnitId(
            firstNonBlank(entries, INTERSTITIAL_KEYS),
            pubPrefix,
            cachedInterstitial.ifBlank { DEFAULT_INTERSTITIAL_ID }
        )
        val resolvedNative = resolveAdUnitId(
            firstNonBlank(entries, NATIVE_KEYS),
            pubPrefix,
            cachedNative.ifBlank { DEFAULT_NATIVE_ID }
        )

        return ResolvedAdConfig(
            showAds = showAds,
            pubId = resolvedPubId,
            appOpenId = resolvedAppOpen,
            interstitialId = resolvedInterstitial,
            nativeId = resolvedNative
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
        val allKeys = SHOW_ADS_KEYS + PUB_ID_KEYS + APP_OPEN_KEYS + INTERSTITIAL_KEYS + NATIVE_KEYS
        for (key in allKeys) {
            try {
                val v = frc.getString(key)
                if (v.isNotEmpty()) {
                    map[key] = v
                }
            } catch (_: Throwable) {
            }
        }
        if (map.isNotEmpty()) {
            applyEntriesMap(context, map)
        }
    }

    private fun applyEntriesMap(context: Context, entries: Map<String, String>) {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(AD_CONFIG_PREFS, Context.MODE_PRIVATE)
        val cachedShowAds = prefs.getBoolean(KEY_SHOW_ADS, true)
        val cachedPubId = prefs.getString(KEY_PUB_ID, DEFAULT_PUB_ID).orEmpty().ifBlank { DEFAULT_PUB_ID }
        val cachedAppOpen = prefs.getString(KEY_APP_OPEN, DEFAULT_APP_OPEN_ID).orEmpty().ifBlank { DEFAULT_APP_OPEN_ID }
        val cachedInter = prefs.getString(KEY_INTERSTITIAL, DEFAULT_INTERSTITIAL_ID).orEmpty().ifBlank { DEFAULT_INTERSTITIAL_ID }
        val cachedNative = prefs.getString(KEY_NATIVE, DEFAULT_NATIVE_ID).orEmpty().ifBlank { DEFAULT_NATIVE_ID }

        val resolved = resolveFromMap(
            entries = entries,
            cachedShowAds = cachedShowAds,
            cachedPubId = cachedPubId,
            cachedAppOpen = cachedAppOpen,
            cachedInterstitial = cachedInter,
            cachedNative = cachedNative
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

        val shouldNotifyManagers = prevSig != sig || readCurrentInStreamNativeId() != (if (config.showAds) config.nativeId else null)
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
                    MobileAds.initialize(appCtx) {}
                } catch (t: Throwable) {
                    Log.w(TAG, "MobileAds re-init after Pub_id change failed", t)
                }
            }
        }

        val nativeChanged = prevSig == null || prevShowAds != config.showAds || prevNativeId != config.nativeId
        if (nativeChanged) {
            mainHandler.post {
                nativeAdConfigRevision.intValue = nativeAdConfigRevision.intValue + 1
            }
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

    fun isUserDismissedOrSuppressed(): Boolean {
        val now = System.currentTimeMillis()
        try {
            val posterCls = Class.forName("com.example.ad.PosterNativeAdViewKt")
            val hiddenField = posterCls.getDeclaredField("hiddenUntilTimeMs").apply { isAccessible = true }
            val hiddenUntil = hiddenField.getLong(null)
            if (hiddenUntil > now) return true
        } catch (_: Throwable) {
        }
        try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            val suppressedField = inStreamCls.getDeclaredField("suppressedUntilTime").apply { isAccessible = true }
            val suppressedUntil = suppressedField.getLong(null)
            if (suppressedUntil > now) return true
        } catch (_: Throwable) {
        }
        return false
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

    private fun triggerInStreamPreload(context: Context) {
        try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            val instance = inStreamCls.getField("INSTANCE").get(null)
            inStreamCls.getMethod("preloadAdMobNativeAd", Context::class.java)
                .invoke(instance, context.applicationContext ?: context)
        } catch (_: Throwable) {
        }
    }

    fun hasVisibleNativeAdView(root: View?): Boolean {
        if (root == null) return false
        if (root is NativeAdView) {
            return root.isShown && root.height > 0 && root.width > 0
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasVisibleNativeAdView(root.getChildAt(i))) {
                    return true
                }
            }
        }
        return false
    }

    suspend fun pulseNativeAdReloadIfAllowed(context: Context) {
        if (!PremiumManager.isAdsAllowed()) return
        if (!lastAppliedShowAds) return
        if (readCurrentInStreamNativeId().isNullOrBlank()) return
        if (isUserDismissedOrSuppressed()) return

        val state = getPosterAdVisibleState() ?: return
        triggerInStreamPreload(context)
        if (state.value) {
            state.value = false
            delay(90L)
        }
        if (!isUserDismissedOrSuppressed() && lastAppliedShowAds && !readCurrentInStreamNativeId().isNullOrBlank()) {
            state.value = true
        }
    }

    suspend fun recoverSplitNativeAdIfNeeded(
        context: Context,
        rootView: View?,
        forceReloadForRevisionChange: Boolean
    ) {
        if (!PremiumManager.isAdsAllowed()) return

        val currentUnitId = readCurrentInStreamNativeId()
        if (currentUnitId.isNullOrBlank() || currentUnitId.startsWith("ca-app-pub-3940256099942544")) {
            PremiumUiHooks.checkRemoteMinimumVersion(context)
        }

        if (forceReloadForRevisionChange) {
            delay(120L)
            if (lastAppliedShowAds && !readCurrentInStreamNativeId().isNullOrBlank()) {
                pulseNativeAdReloadIfAllowed(context)
            }
        }

        val retryDelaysMs = longArrayOf(3500L, 6500L, 10000L)
        for (waitMs in retryDelaysMs) {
            delay(waitMs)
            if (!PremiumManager.isAdsAllowed() || !lastAppliedShowAds) return
            if (hasVisibleNativeAdView(rootView)) return
            if (isUserDismissedOrSuppressed()) continue
            if (readCurrentInStreamNativeId().isNullOrBlank()) {
                PremiumUiHooks.checkRemoteMinimumVersion(context)
                continue
            }
            pulseNativeAdReloadIfAllowed(context)
        }
    }
}
