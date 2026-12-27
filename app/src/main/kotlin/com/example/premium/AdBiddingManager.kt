package com.example.premium

import android.app.Activity
import android.content.Context
import android.util.Log
import com.google.android.gms.ads.AdInspectorError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.ResponseInfo
import com.google.android.gms.ads.initialization.AdapterStatus
import com.google.android.gms.ads.initialization.InitializationStatus
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates Google AdMob Real-Time Partner Bidding (Mediation) adapter initialization,
 * Google UMP privacy consent, adapter readiness telemetry, and Ad Inspector diagnostics.
 */
internal object AdBiddingManager {

    private const val TAG = "AdBiddingManager"
    private const val ONBOARDING_PREFS = "hypnotix_prefs"
    private const val KEY_LANG_SETUP = "has_completed_language_setup"
    private const val KEY_ONBOARDING = "has_completed_onboarding"

    internal data class PartnerAdapterStatus(
        val adapterClassName: String,
        val partnerName: String,
        val isReady: Boolean,
        val latencyMs: Int,
        val description: String
    )

    internal data class BiddingStatusSnapshot(
        val isSdkInitialized: Boolean = false,
        val canRequestAds: Boolean = true,
        val privacyOptionsRequired: Boolean = false,
        val totalAdapters: Int = 0,
        val readyAdapters: Int = 0,
        val partners: List<PartnerAdapterStatus> = emptyList(),
        val lastWinningAdapter: String = ""
    )

    private val sdkInitStarted = AtomicBoolean(false)
    private val consentFlowAttempted = AtomicBoolean(false)
    private val requestConfigApplied = AtomicBoolean(false)

    private val _status = MutableStateFlow(BiddingStatusSnapshot())
    val status: StateFlow<BiddingStatusSnapshot> = _status.asStateFlow()

    @JvmStatic
    fun onActivityCreated(activity: Activity) {
        val appCtx = activity.applicationContext ?: return
        refreshCachedConsentSnapshot(appCtx)
        ensureBiddingInitialized(appCtx)
    }

    @JvmStatic
    fun onActivityResumed(activity: Activity) {
        val appCtx = activity.applicationContext ?: return
        refreshCachedConsentSnapshot(appCtx)
        ensureBiddingInitialized(appCtx)
        requestConsentIfEligible(activity)
    }

    @JvmStatic
    fun ensureBiddingInitialized(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        applyRequestConfigurationOnce()

        if (!sdkInitStarted.compareAndSet(false, true)) {
            refreshAdapterStatusesFromSdk()
            return
        }

        try {
            MobileAds.initialize(appCtx) { initStatus ->
                handleInitializationStatus(initStatus)
            }
        } catch (t: Throwable) {
            sdkInitStarted.set(false)
            Log.w(TAG, "MobileAds bidding initialization failed: ${t.message}")
        }
    }

    private fun applyRequestConfigurationOnce() {
        if (!requestConfigApplied.compareAndSet(false, true)) return
        try {
            val current = MobileAds.getRequestConfiguration()
            val updated = current.toBuilder()
                .setTagForChildDirectedTreatment(
                    RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_FALSE
                )
                .setTagForUnderAgeOfConsent(
                    RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_FALSE
                )
                .build()
            MobileAds.setRequestConfiguration(updated)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed applying RequestConfiguration: ${t.message}")
        }
    }

    private fun handleInitializationStatus(initStatus: InitializationStatus?) {
        if (initStatus == null) return
        val statusMap = initStatus.adapterStatusMap
        val parsed = statusMap.entries.map { (className, adapterStatus) ->
            PartnerAdapterStatus(
                adapterClassName = className,
                partnerName = mapPartnerDisplayName(className),
                isReady = adapterStatus.initializationState == AdapterStatus.State.READY,
                latencyMs = adapterStatus.latency,
                description = adapterStatus.description
            )
        }.sortedWith(compareByDescending<PartnerAdapterStatus> { it.isReady }.thenBy { it.partnerName })

        val readyCount = parsed.count { it.isReady }
        _status.value = _status.value.copy(
            isSdkInitialized = true,
            totalAdapters = parsed.size,
            readyAdapters = readyCount,
            partners = parsed
        )

        val summary = parsed.joinToString(", ") {
            "${it.partnerName}=${if (it.isReady) "READY" else "NOT_READY"}(${it.latencyMs}ms)"
        }
        Log.d(TAG, "Partner bidding adapters initialized ($readyCount/${parsed.size} ready): $summary")
    }

    private fun refreshAdapterStatusesFromSdk() {
        try {
            val existing = MobileAds.getInitializationStatus() ?: return
            if (_status.value.partners.size < existing.adapterStatusMap.size) {
                handleInitializationStatus(existing)
            }
        } catch (_: Throwable) {
        }
    }

    private fun requestConsentIfEligible(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode) return
        if (!isOnboardingCompleted(activity)) return
        if (!consentFlowAttempted.compareAndSet(false, true)) return

        try {
            val appCtx = activity.applicationContext
            val consentInfo = UserMessagingPlatform.getConsentInformation(appCtx)
            val params = ConsentRequestParameters.Builder()
                .setTagForUnderAgeOfConsent(false)
                .build()

            consentInfo.requestConsentInfoUpdate(
                activity,
                params,
                {
                    updateConsentSnapshot(consentInfo, blockOnlyWhenRequired = true)
                    if (activity.isFinishing || activity.isDestroyed) {
                        return@requestConsentInfoUpdate
                    }
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                        if (formError != null) {
                            Log.d(TAG, "UMP consent form skipped/info: ${formError.message}")
                        }
                        updateConsentSnapshot(consentInfo, blockOnlyWhenRequired = true)
                        propagatePartnerConsentFlags(appCtx, consentInfo.canRequestAds())
                        if (consentInfo.canRequestAds()) {
                            ensureBiddingInitialized(appCtx)
                            triggerNativePreloadAfterConsent(appCtx)
                        }
                    }
                },
                { requestError ->
                    Log.d(TAG, "UMP consent info update skipped: ${requestError.message}")
                    updateConsentSnapshot(consentInfo, blockOnlyWhenRequired = true)
                }
            )
        } catch (t: Throwable) {
            Log.w(TAG, "UMP consent flow error: ${t.message}")
        }
    }

    private fun refreshCachedConsentSnapshot(appCtx: Context) {
        try {
            val consentInfo = UserMessagingPlatform.getConsentInformation(appCtx)
            updateConsentSnapshot(consentInfo, blockOnlyWhenRequired = true)
        } catch (_: Throwable) {
        }
    }

    private fun updateConsentSnapshot(
        consentInfo: ConsentInformation,
        blockOnlyWhenRequired: Boolean = false
    ) {
        val privacyRequired =
            consentInfo.privacyOptionsRequirementStatus ==
                ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        val effectiveCanRequestAds = if (blockOnlyWhenRequired &&
            consentInfo.consentStatus == ConsentInformation.ConsentStatus.UNKNOWN
        ) {
            _status.value.canRequestAds
        } else {
            consentInfo.canRequestAds()
        }
        _status.value = _status.value.copy(
            canRequestAds = effectiveCanRequestAds,
            privacyOptionsRequired = privacyRequired
        )
    }

    private fun triggerNativePreloadAfterConsent(appCtx: Context) {
        try {
            val inStreamCls = Class.forName("com.example.ad.InStreamAdManager")
            val instance = inStreamCls.getField("INSTANCE").get(null)
            inStreamCls.getMethod("preloadAdMobNativeAd", Context::class.java)
                .invoke(instance, appCtx)
        } catch (_: Throwable) {
        }
    }

    /**
     * Propagates consent choice to bundled real-time bidding partner SDKs when present.
     * Uses safe reflection so version/API differences in partner SDKs never crash.
     */
    private fun propagatePartnerConsentFlags(appCtx: Context, hasConsent: Boolean) {
        // AppLovin SDK privacy flag
        tryInvokeStatic(
            "com.applovin.sdk.AppLovinPrivacySettings",
            "setHasUserConsent",
            arrayOf(Boolean::class.javaPrimitiveType!!, Context::class.java),
            arrayOf(hasConsent, appCtx)
        )
        // Liftoff / Vungle GDPR status
        try {
            val cls = Class.forName("com.vungle.ads.VunglePrivacySettings")
            cls.getMethod(
                "setGDPRStatus",
                Boolean::class.javaPrimitiveType!!,
                String::class.java
            ).invoke(null, hasConsent, "1.0.0")
        } catch (_: Throwable) {
        }
        // ironSource / LevelPlay consent
        tryInvokeStatic(
            "com.ironsource.mediationsdk.IronSource",
            "setConsent",
            arrayOf(Boolean::class.javaPrimitiveType!!),
            arrayOf(hasConsent)
        )
    }

    private fun tryInvokeStatic(
        className: String,
        methodName: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any?>
    ) {
        try {
            val cls = Class.forName(className)
            cls.getMethod(methodName, *paramTypes).invoke(null, *args)
        } catch (_: Throwable) {
        }
    }

    private fun isOnboardingCompleted(context: Context): Boolean {
        return try {
            val prefs = context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
            prefs.getBoolean(KEY_LANG_SETUP, false) && prefs.getBoolean(KEY_ONBOARDING, false)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun recordWinningAdapter(responseInfo: ResponseInfo?) {
        val className = responseInfo?.loadedAdapterResponseInfo?.adapterClassName ?: return
        val partner = mapPartnerDisplayName(className)
        _status.value = _status.value.copy(lastWinningAdapter = partner)
        Log.d(TAG, "Winning ad bid served by: $partner ($className)")
    }

    @JvmStatic
    fun showPrivacyOptionsForm(activity: Activity, onCompleted: ((String?) -> Unit)? = null) {
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                val info = UserMessagingPlatform.getConsentInformation(activity.applicationContext)
                updateConsentSnapshot(info)
                propagatePartnerConsentFlags(activity.applicationContext, info.canRequestAds())
                onCompleted?.invoke(formError?.message)
            }
        } catch (t: Throwable) {
            onCompleted?.invoke(t.message)
        }
    }

    @JvmStatic
    fun openAdInspector(activity: Activity, onClosed: ((AdInspectorError?) -> Unit)? = null) {
        try {
            MobileAds.openAdInspector(activity) { error ->
                if (error != null) {
                    Log.w(TAG, "Ad Inspector closed with error: ${error.message}")
                }
                onClosed?.invoke(error)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "openAdInspector failed: ${t.message}")
            onClosed?.invoke(null)
        }
    }

    internal fun mapPartnerDisplayName(adapterClassName: String): String {
        val lower = adapterClassName.lowercase()
        return when {
            lower.contains("mobileadsadapter") || lower.contains("gms.ads") -> "Google AdMob"
            lower.contains("facebook") || lower.contains("meta") -> "Meta Audience Network"
            lower.contains("applovin") -> "AppLovin"
            lower.contains("vungle") || lower.contains("liftoff") -> "Liftoff / Vungle"
            lower.contains("unity") -> "Unity Ads"
            lower.contains("inmobi") -> "InMobi"
            lower.contains("fyber") || lower.contains("inneractive") -> "DT Exchange"
            lower.contains("ironsource") -> "ironSource"
            lower.contains("mintegral") -> "Mintegral"
            lower.contains("pangle") -> "Pangle"
            else -> adapterClassName.substringAfterLast('.')
        }
    }
}
