package com.example.premium

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

object PlayStoreUpdatePrompt {
    private const val TAG = "PlayStoreUpdatePrompt"
    private const val PREFS_NAME = "hypnotix_play_update_prefs"
    private const val KEY_LAST_SHOWN_AT_MS = "last_shown_at_ms"
    private const val KEY_LAST_SHOWN_VERSION_CODE = "last_shown_version_code"
    private const val KEY_LAST_SHOWN_VERSION_NAME = "last_shown_version_name"

    internal const val REMINDER_INTERVAL_MS = 15L * 24L * 60L * 60L * 1000L
    private const val CHECK_THROTTLE_MS = 60_000L
    private const val WEB_SUCCESS_COOLDOWN_MS = 10L * 60L * 1000L
    private const val WEB_RETRY_COOLDOWN_MS = 30_000L
    private const val INITIAL_SHOW_DELAY_MS = 1_100L
    private const val RESUME_PENDING_DELAY_MS = 400L
    private const val AD_WAIT_RETRY_MS = 900L
    private const val PLAY_STORE_TIMEOUT_MS = 10_000

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playCoreCheckInFlight = AtomicBoolean(false)
    private val webCheckInFlight = AtomicBoolean(false)

    internal data class UpdateCandidate(
        val versionCode: Int,
        val versionName: String
    )

    internal sealed class ManualCheckResult {
        data class UpToDate(val installedVersion: String) : ManualCheckResult()
        data class UpdateAvailable(
            val availableVersionCode: Int,
            val availableVersionName: String,
            val installedVersion: String
        ) : ManualCheckResult()
        data class CheckFailed(val installedVersion: String) : ManualCheckResult()
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastPlayCoreCheckAtMs: Long = 0L

    @Volatile
    private var lastWebCheckSuccessAtMs: Long = 0L

    @Volatile
    private var lastWebCheckAttemptAtMs: Long = 0L

    @Volatile
    private var pendingCandidate: UpdateCandidate? = null

    @Volatile
    private var activeDialogRef: WeakReference<Dialog>? = null

    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var resumedActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var adDeferralCount: Int = 0

    private const val MAX_AD_DEFERRAL_RETRIES = 6

    private val scheduledCheckRunnable = Runnable {
        val ctx = appContext ?: resumedActivityRef?.get()?.applicationContext ?: return@Runnable
        runUpdateChecksIfEligible(ctx)
    }

    private val retryPendingShowRunnable = Runnable {
        tryShowPendingPrompt()
    }

    fun onMainActivityCreated(activity: Activity) {
        if (!isHostEligible(activity)) return
        appContext = activity.applicationContext
    }

    fun onActivityResumed(activity: Activity) {
        if (!isHostEligible(activity)) return
        appContext = activity.applicationContext
        resumedActivityRef = WeakReference(activity)

        if (pendingCandidate != null) {
            mainHandler.removeCallbacks(retryPendingShowRunnable)
            mainHandler.postDelayed(retryPendingShowRunnable, RESUME_PENDING_DELAY_MS)
        }
        scheduleCheck(activity)
    }

    fun ensureCheckScheduled(activity: Activity) {
        if (!isHostEligible(activity)) return
        appContext = activity.applicationContext
        if (resumedActivityRef?.get() == null && !activity.isFinishing && !activity.isDestroyed) {
            resumedActivityRef = WeakReference(activity)
        }
        if (pendingCandidate != null) {
            mainHandler.removeCallbacks(retryPendingShowRunnable)
            mainHandler.postDelayed(retryPendingShowRunnable, RESUME_PENDING_DELAY_MS)
        }
        scheduleCheck(activity)
    }

    fun onActivityPaused(activity: Activity) {
        if (resumedActivityRef?.get() === activity) {
            resumedActivityRef = null
        }
    }

    fun scheduleCheck(activity: Activity) {
        if (!isActivityEligible(activity)) return
        appContext = activity.applicationContext
        mainHandler.removeCallbacks(scheduledCheckRunnable)
        mainHandler.postDelayed(scheduledCheckRunnable, INITIAL_SHOW_DELAY_MS)
    }

    fun onActivityDestroyed(activity: Activity) {
        if (resumedActivityRef?.get() === activity) {
            resumedActivityRef = null
        }
        val currentAct = activeActivityRef?.get()
        if (currentAct === activity) {
            dismissActiveDialogQuietly()
        }
    }

    private fun isHostEligible(activity: Activity): Boolean {
        if (activity is SubscriptionActivity) return false
        return PremiumUiHooks.isMainActivity(activity)
    }

    private fun isActivityInForeground(activity: Activity): Boolean {
        return resumedActivityRef?.get() === activity
    }

    private fun isActivityEligible(activity: Activity): Boolean {
        if (!isHostEligible(activity)) return false
        if (activity.isFinishing || activity.isDestroyed) return false
        if (activity.isInPictureInPictureMode) return false
        if (PremiumUiHooks.isForceUpdateActive()) return false
        return true
    }

    fun getInstalledVersionNamePublic(context: Context): String {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        return getInstalledVersionName(appCtx)
    }

    internal fun evaluateManualUpdateResult(
        installedVersionCode: Long,
        installedVersionName: String,
        playCoreAvailableCode: Int?,
        playCoreUpdateAvailable: Boolean,
        playCoreQuerySucceeded: Boolean,
        playStoreLiveVersion: String?
    ): ManualCheckResult {
        val liveClean = playStoreLiveVersion?.trim().orEmpty()
        val hasSemanticUpdate = liveClean.isNotEmpty() &&
            installedVersionName.isNotBlank() &&
            isSemanticVersionOlder(installedVersionName, liveClean)
        val hasPlayCoreUpdate = playCoreUpdateAvailable &&
            playCoreAvailableCode != null &&
            playCoreAvailableCode > 0 &&
            playCoreAvailableCode.toLong() > installedVersionCode

        if (hasSemanticUpdate || hasPlayCoreUpdate) {
            return ManualCheckResult.UpdateAvailable(
                availableVersionCode = if (hasPlayCoreUpdate) playCoreAvailableCode ?: 0 else 0,
                availableVersionName = if (hasSemanticUpdate) liveClean else "",
                installedVersion = installedVersionName
            )
        }

        if (playStoreLiveVersion != null || playCoreQuerySucceeded) {
            return ManualCheckResult.UpToDate(installedVersionName)
        }

        return ManualCheckResult.CheckFailed(installedVersionName)
    }

    internal fun checkUpdatesManually(
        context: Context,
        onResult: (ManualCheckResult) -> Unit
    ) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx

        val installedCode = getInstalledVersionCode(appCtx)
        val installedName = getInstalledVersionName(appCtx)
        val pkgName = appCtx.packageName.ifBlank { "com.hypnotix.iptv" }

        try {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            clearPromptStateIfInstalledUpdated(prefs, installedCode, installedName)
        } catch (_: Throwable) {
        }

        ioScope.launch {
            val webDeferred = async {
                try {
                    fetchPlayStoreLiveVersionName(pkgName)
                } catch (_: Throwable) {
                    null
                }
            }

            val playCoreDeferred = CompletableDeferred<Pair<Boolean, AppUpdateInfo?>>()
            try {
                val appUpdateManager = AppUpdateManagerFactory.create(appCtx)
                appUpdateManager.appUpdateInfo
                    .addOnSuccessListener { info ->
                        playCoreDeferred.complete(true to info)
                    }
                    .addOnFailureListener {
                        playCoreDeferred.complete(false to null)
                    }
            } catch (_: Throwable) {
                playCoreDeferred.complete(false to null)
            }

            val playCoreOutcome = withTimeoutOrNull(5_000L) {
                playCoreDeferred.await()
            } ?: (false to null)

            val playStoreLiveVersion = webDeferred.await()
            if (playStoreLiveVersion != null) {
                lastWebCheckSuccessAtMs = System.currentTimeMillis()
            }

            val playCoreSucceeded = playCoreOutcome.first
            val info = playCoreOutcome.second
            val availableCode = info?.availableVersionCode()
            val availability = info?.updateAvailability()
            val playCoreHasUpdate = playCoreSucceeded &&
                info != null &&
                (availability == UpdateAvailability.UPDATE_AVAILABLE ||
                    availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) &&
                availableCode != null &&
                availableCode > 0 &&
                availableCode.toLong() > installedCode

            val result = evaluateManualUpdateResult(
                installedVersionCode = installedCode,
                installedVersionName = installedName,
                playCoreAvailableCode = availableCode,
                playCoreUpdateAvailable = playCoreHasUpdate,
                playCoreQuerySucceeded = playCoreSucceeded,
                playStoreLiveVersion = playStoreLiveVersion
            )

            mainHandler.post {
                onResult(result)
            }
        }
    }

    private fun runUpdateChecksIfEligible(rawContext: Context) {
        val appCtx = rawContext.applicationContext
        if (PremiumUiHooks.isForceUpdateActive()) return

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val currentVersionCode = getInstalledVersionCode(appCtx)
        val currentVersionName = getInstalledVersionName(appCtx)
        clearPromptStateIfInstalledUpdated(prefs, currentVersionCode, currentVersionName)

        // If we already discovered an update earlier (e.g. while an AppOpen ad was showing), show it first
        if (pendingCandidate != null) {
            tryShowPendingPrompt()
            return
        }

        val nowMs = System.currentTimeMillis()
        val canRunPlayCore = (nowMs - lastPlayCoreCheckAtMs) >= CHECK_THROTTLE_MS
        if (!canRunPlayCore) {
            triggerPlayStoreWebCheckIfDue(appCtx)
            return
        }

        if (!playCoreCheckInFlight.compareAndSet(false, true)) return
        lastPlayCoreCheckAtMs = nowMs

        try {
            val appUpdateManager = AppUpdateManagerFactory.create(appCtx)
            appUpdateManager.appUpdateInfo
                .addOnSuccessListener { appUpdateInfo ->
                    playCoreCheckInFlight.set(false)
                    handleAppUpdateInfo(appCtx, appUpdateInfo)
                }
                .addOnFailureListener { error ->
                    playCoreCheckInFlight.set(false)
                    Log.d(TAG, "Play Core AppUpdateManager unavailable (${error.message}), checking Play Store listing")
                    triggerPlayStoreWebCheckIfDue(appCtx)
                }
        } catch (t: Throwable) {
            playCoreCheckInFlight.set(false)
            Log.w(TAG, "AppUpdateManager query failed, falling back to Play Store listing", t)
            triggerPlayStoreWebCheckIfDue(appCtx)
        }
    }

    private fun handleAppUpdateInfo(
        appCtx: Context,
        info: AppUpdateInfo
    ) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val currentVersionCode = getInstalledVersionCode(appCtx)
        val currentVersionName = getInstalledVersionName(appCtx)
        val availableVersionCode = info.availableVersionCode()
        val availability = info.updateAvailability()

        val isPlayCoreUpdateAvailable =
            (availability == UpdateAvailability.UPDATE_AVAILABLE ||
                availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) &&
                availableVersionCode > 0 &&
                availableVersionCode.toLong() > currentVersionCode

        if (!isPlayCoreUpdateAvailable) {
            // Play Store IPC metadata cache can lag hours/days after a Play Console release;
            // fall back immediately to checking the live Play Store listing.
            triggerPlayStoreWebCheckIfDue(appCtx)
            return
        }

        val candidate = UpdateCandidate(versionCode = availableVersionCode, versionName = "")
        val nowMs = System.currentTimeMillis()
        val lastShownAtMs = readSanitizedLastShownAtMs(prefs, nowMs)
        val lastShownVersionCode = prefs.getInt(KEY_LAST_SHOWN_VERSION_CODE, 0)
        val lastShownVersionName = prefs.getString(KEY_LAST_SHOWN_VERSION_NAME, "") ?: ""

        if (shouldShowPromptNow(
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName,
                availableVersionCode = candidate.versionCode,
                availableVersionName = candidate.versionName,
                lastShownAtMs = lastShownAtMs,
                lastShownVersionCode = lastShownVersionCode,
                lastShownVersionName = lastShownVersionName,
                nowMs = nowMs
            )
        ) {
            pendingCandidate = candidate
            adDeferralCount = 0
            tryShowPendingPrompt()
        } else {
            // Even if AppUpdateManager still points at an older cached release, verify live Play Store listing
            triggerPlayStoreWebCheckIfDue(appCtx)
        }
    }

    private fun triggerPlayStoreWebCheckIfDue(appCtx: Context) {
        if (PremiumUiHooks.isForceUpdateActive()) return
        val nowMs = System.currentTimeMillis()
        if (lastWebCheckSuccessAtMs > 0L && (nowMs - lastWebCheckSuccessAtMs) < WEB_SUCCESS_COOLDOWN_MS) {
            return
        }
        if (lastWebCheckAttemptAtMs > 0L && (nowMs - lastWebCheckAttemptAtMs) < WEB_RETRY_COOLDOWN_MS) {
            return
        }
        if (!webCheckInFlight.compareAndSet(false, true)) return
        lastWebCheckAttemptAtMs = nowMs

        ioScope.launch {
            try {
                val pkgName = appCtx.packageName.ifBlank { "com.hypnotix.iptv" }
                val liveVersion = fetchPlayStoreLiveVersionName(pkgName)
                if (liveVersion != null) {
                    lastWebCheckSuccessAtMs = System.currentTimeMillis()
                    val installedVersionName = getInstalledVersionName(appCtx)
                    if (isSemanticVersionOlder(installedVersionName, liveVersion)) {
                        val candidate = UpdateCandidate(versionCode = 0, versionName = liveVersion)
                        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        val checkNowMs = System.currentTimeMillis()
                        val lastShownAtMs = readSanitizedLastShownAtMs(prefs, checkNowMs)
                        val lastShownVersionCode = prefs.getInt(KEY_LAST_SHOWN_VERSION_CODE, 0)
                        val lastShownVersionName = prefs.getString(KEY_LAST_SHOWN_VERSION_NAME, "") ?: ""
                        if (shouldShowPromptNow(
                                currentVersionCode = getInstalledVersionCode(appCtx),
                                currentVersionName = installedVersionName,
                                availableVersionCode = candidate.versionCode,
                                availableVersionName = candidate.versionName,
                                lastShownAtMs = lastShownAtMs,
                                lastShownVersionCode = lastShownVersionCode,
                                lastShownVersionName = lastShownVersionName,
                                nowMs = checkNowMs
                            )
                        ) {
                            pendingCandidate = candidate
                            adDeferralCount = 0
                            mainHandler.post { tryShowPendingPrompt() }
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.d(TAG, "Play Store live listing check failed: ${t.message}")
            } finally {
                webCheckInFlight.set(false)
            }
        }
    }

    private fun fetchPlayStoreLiveVersionName(packageName: String): String? {
        val urls = listOf(
            "https://play.google.com/store/apps/details?id=$packageName&hl=en&gl=US",
            "https://play.google.com/store/apps/details?id=$packageName&hl=en"
        )
        for (urlStr in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = PLAY_STORE_TIMEOUT_MS
                    readTimeout = PLAY_STORE_TIMEOUT_MS
                    useCaches = false
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"
                    )
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                    setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                    setRequestProperty("Pragma", "no-cache")
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val parsed = extractPlayStoreVersionFromHtml(html, packageName)
                    if (!parsed.isNullOrBlank()) {
                        return parsed
                    }
                    // HTTP 200 succeeded even if Play Store returned "Varies with device"
                    if (html.contains(packageName)) {
                        return ""
                    }
                }
            } catch (t: Throwable) {
                Log.d(TAG, "Play Store HTTP query error for $urlStr: ${t.message}")
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
        return null
    }

    private val afInitDataRegex = Regex(
        """AF_initDataCallback\(\{(.*?data:(.*?)),\s*sideChannel:""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val key141VersionRegex = Regex(
        """"141"\s*:\s*\[\[\[\s*"([0-9]+(?:\.[0-9]+)+(?:[a-zA-Z0-9._+-]*)?)"\s*\]\]"""
    )
    private val positionalVersionTupleRegex = Regex(
        """\[\[\[\s*"([0-9]+(?:\.[0-9]+)+(?:[a-zA-Z0-9._+-]*)?)"\s*\]\]\s*,\s*\[\[\[\s*\d{2}\s*\]\]"""
    )
    private val validVersionFormatRegex = Regex("""^\d+(?:\.\d+)+(?:[a-zA-Z0-9._+-]*)?$""")

    internal fun extractPlayStoreVersionFromHtml(html: String, packageName: String): String? {
        if (html.isBlank() || packageName.isBlank()) return null

        val quotedPkg = "\"$packageName\""
        val blocks = afInitDataRegex.findAll(html).toList()
        if (blocks.isNotEmpty()) {
            // Prioritize ds:5 primary details block first, then any block referencing packageName
            val prioritizedBlocks = blocks.sortedByDescending { match ->
                val headerAndData = match.groupValues[1]
                when {
                    headerAndData.contains("ds:5") && headerAndData.contains(quotedPkg) -> 2
                    headerAndData.contains(quotedPkg) -> 1
                    else -> 0
                }
            }

            for (match in prioritizedBlocks) {
                val blockBody = match.groupValues[1]
                if (!blockBody.contains(quotedPkg)) continue

                val key141 = key141VersionRegex.find(blockBody)?.groupValues?.getOrNull(1)?.trim()
                if (isPlausiblePlayVersion(key141)) {
                    return key141
                }
                val tupleMatch = positionalVersionTupleRegex.find(blockBody)?.groupValues?.getOrNull(1)?.trim()
                if (isPlausiblePlayVersion(tupleMatch)) {
                    return tupleMatch
                }
            }
            return null
        }

        // Compact HTML / unit-test snippet fallback: still require exact packageName match + strict Play Store node
        if (!html.contains(quotedPkg)) return null
        val key141 = key141VersionRegex.find(html)?.groupValues?.getOrNull(1)?.trim()
        if (isPlausiblePlayVersion(key141)) return key141
        val tupleMatch = positionalVersionTupleRegex.find(html)?.groupValues?.getOrNull(1)?.trim()
        if (isPlausiblePlayVersion(tupleMatch)) return tupleMatch
        return null
    }

    private fun isPlausiblePlayVersion(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        if (candidate.length > 24) return false
        return validVersionFormatRegex.matches(candidate)
    }

    internal fun isSemanticVersionOlder(currentVersion: String, availableVersion: String): Boolean {
        val curParts = parseNumericVersionParts(currentVersion)
        val availParts = parseNumericVersionParts(availableVersion)
        if (curParts.isEmpty() || availParts.isEmpty()) return false

        val maxLen = maxOf(curParts.size, availParts.size)
        for (i in 0 until maxLen) {
            val c = curParts.getOrElse(i) { 0 }
            val a = availParts.getOrElse(i) { 0 }
            if (c < a) return true
            if (c > a) return false
        }
        return false
    }

    private fun parseNumericVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isBlank()) return emptyList()
        val numericPrefix = cleaned.takeWhile { it.isDigit() || it == '.' }
        if (numericPrefix.isBlank()) return emptyList()
        return numericPrefix.split('.')
            .filter { it.isNotBlank() }
            .map { it.toIntOrNull() ?: return emptyList() }
    }

    internal fun shouldShowPromptNow(
        currentVersionCode: Long,
        availableVersionCode: Int,
        lastShownAtMs: Long,
        lastShownVersionCode: Int,
        nowMs: Long
    ): Boolean {
        return shouldShowPromptNow(
            currentVersionCode = currentVersionCode,
            currentVersionName = "",
            availableVersionCode = availableVersionCode,
            availableVersionName = "",
            lastShownAtMs = lastShownAtMs,
            lastShownVersionCode = lastShownVersionCode,
            lastShownVersionName = "",
            nowMs = nowMs
        )
    }

    internal fun shouldShowPromptNow(
        currentVersionCode: Long,
        currentVersionName: String,
        availableVersionCode: Int,
        availableVersionName: String,
        lastShownAtMs: Long,
        lastShownVersionCode: Int,
        lastShownVersionName: String,
        nowMs: Long
    ): Boolean {
        val hasCodeUpdate = availableVersionCode > 0 && availableVersionCode.toLong() > currentVersionCode
        val hasNameUpdate =
            availableVersionName.isNotBlank() &&
                currentVersionName.isNotBlank() &&
                isSemanticVersionOlder(currentVersionName, availableVersionName)

        if (!hasCodeUpdate && !hasNameUpdate) {
            return false
        }
        if (lastShownAtMs <= 0L) {
            return true
        }
        if (lastShownVersionCode > 0 && currentVersionCode >= lastShownVersionCode.toLong()) {
            return true
        }
        if (lastShownVersionCode == 0 &&
            lastShownVersionName.isNotBlank() &&
            currentVersionName.isNotBlank() &&
            !isSemanticVersionOlder(currentVersionName, lastShownVersionName)
        ) {
            return true
        }
        // Always alert immediately when Play Store publishes a strictly newer release than the one previously dismissed
        if (availableVersionCode > 0 && lastShownVersionCode > 0 && availableVersionCode > lastShownVersionCode) {
            return true
        }
        if (availableVersionName.isNotBlank() &&
            lastShownVersionName.isNotBlank() &&
            isSemanticVersionOlder(lastShownVersionName, availableVersionName)
        ) {
            return true
        }
        if (nowMs < lastShownAtMs) {
            return false
        }
        return (nowMs - lastShownAtMs) >= REMINDER_INTERVAL_MS
    }

    private fun tryShowPendingPrompt() {
        mainHandler.post {
            val candidate = pendingCandidate ?: return@post
            val activity = resumedActivityRef?.get()
            if (activity == null || !isActivityInForeground(activity) || !isActivityEligible(activity)) {
                return@post
            }
            val adActive = PremiumUiHooks.isFullScreenOrOpenAdActive()
            val windowReady = activity.window?.decorView?.windowToken != null
            if (!windowReady || (adActive && adDeferralCount < MAX_AD_DEFERRAL_RETRIES)) {
                if (adActive) adDeferralCount++
                mainHandler.removeCallbacks(retryPendingShowRunnable)
                mainHandler.postDelayed(retryPendingShowRunnable, AD_WAIT_RETRY_MS)
                return@post
            }
            adDeferralCount = 0

            val prefs = activity.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val nowMs = System.currentTimeMillis()
            val lastShownAtMs = readSanitizedLastShownAtMs(prefs, nowMs)
            val lastShownVersionCode = prefs.getInt(KEY_LAST_SHOWN_VERSION_CODE, 0)
            val lastShownVersionName = prefs.getString(KEY_LAST_SHOWN_VERSION_NAME, "") ?: ""

            if (!shouldShowPromptNow(
                    currentVersionCode = getInstalledVersionCode(activity.applicationContext),
                    currentVersionName = getInstalledVersionName(activity.applicationContext),
                    availableVersionCode = candidate.versionCode,
                    availableVersionName = candidate.versionName,
                    lastShownAtMs = lastShownAtMs,
                    lastShownVersionCode = lastShownVersionCode,
                    lastShownVersionName = lastShownVersionName,
                    nowMs = nowMs
                )
            ) {
                pendingCandidate = null
                return@post
            }

            val existing = activeDialogRef?.get()
            if (existing != null && existing.isShowing) {
                return@post
            }

            try {
                val isDark = PremiumUiHooks.isAppInDarkMode(activity)
                val dialog = buildMinimalDialog(activity, isDark)
                activeDialogRef = WeakReference(dialog)
                activeActivityRef = WeakReference(activity)
                dialog.show()
                if (dialog.isShowing) {
                    recordPromptShown(prefs, System.currentTimeMillis(), candidate.versionCode, candidate.versionName)
                    pendingCandidate = null
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to show Play Store update dialog", t)
            }
        }
    }

    private fun clearPromptStateIfInstalledUpdated(
        prefs: SharedPreferences,
        currentVersionCode: Long,
        currentVersionName: String
    ) {
        val lastShownAtMs = prefs.getLong(KEY_LAST_SHOWN_AT_MS, 0L)
        if (lastShownAtMs <= 0L) return
        val lastShownCode = prefs.getInt(KEY_LAST_SHOWN_VERSION_CODE, 0)
        val lastShownName = prefs.getString(KEY_LAST_SHOWN_VERSION_NAME, "") ?: ""

        val updatedByCode = lastShownCode > 0 && currentVersionCode >= lastShownCode.toLong()
        val updatedByName =
            lastShownCode == 0 &&
                lastShownName.isNotBlank() &&
                currentVersionName.isNotBlank() &&
                !isSemanticVersionOlder(currentVersionName, lastShownName)

        if (updatedByCode || updatedByName) {
            clearPromptState(prefs)
        }
    }

    private fun readSanitizedLastShownAtMs(prefs: SharedPreferences, nowMs: Long): Long {
        val saved = prefs.getLong(KEY_LAST_SHOWN_AT_MS, 0L)
        if (saved > nowMs && nowMs > 0L) {
            prefs.edit().putLong(KEY_LAST_SHOWN_AT_MS, nowMs).apply()
            return nowMs
        }
        return saved
    }

    private fun recordPromptShown(
        prefs: SharedPreferences,
        nowMs: Long,
        availableVersionCode: Int,
        availableVersionName: String
    ) {
        prefs.edit()
            .putLong(KEY_LAST_SHOWN_AT_MS, nowMs)
            .putInt(KEY_LAST_SHOWN_VERSION_CODE, availableVersionCode)
            .putString(KEY_LAST_SHOWN_VERSION_NAME, availableVersionName)
            .apply()
    }

    private fun clearPromptState(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_LAST_SHOWN_AT_MS)
            .remove(KEY_LAST_SHOWN_VERSION_CODE)
            .remove(KEY_LAST_SHOWN_VERSION_NAME)
            .apply()
    }

    private fun getInstalledVersionCode(context: Context): Long {
        return try {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = PackageInfoCompat.getLongVersionCode(pkgInfo)
            if (code > 0L) code else maxOf(BuildConfig.VERSION_CODE.toLong(), 10L)
        } catch (_: Throwable) {
            maxOf(BuildConfig.VERSION_CODE.toLong(), 10L)
        }
    }

    private fun getInstalledVersionName(context: Context): String {
        return try {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pkgInfo.versionName?.trim().orEmpty().ifEmpty { "1.5.0" }
        } catch (_: Throwable) {
            "1.5.0"
        }
    }

    private fun buildMinimalDialog(activity: Activity, isDark: Boolean): Dialog {
        val cardBg = if (isDark) Color.parseColor("#18181B") else Color.parseColor("#FFFFFF")
        val cardBorder = if (isDark) Color.parseColor("#2E2E33") else Color.parseColor("#E4E4E7")
        val titleColor = if (isDark) Color.parseColor("#FFFFFF") else Color.parseColor("#111113")
        val bodyColor = if (isDark) Color.parseColor("#B4B4BC") else Color.parseColor("#52525B")
        val primaryBtnBg = Color.parseColor("#E50914")
        val primaryBtnText = Color.parseColor("#FFFFFF")
        val secondaryBtnBg = if (isDark) Color.parseColor("#242429") else Color.parseColor("#F4F4F5")
        val secondaryBtnBorder = if (isDark) Color.parseColor("#32323A") else Color.parseColor("#E4E4E7")
        val secondaryBtnText = if (isDark) Color.parseColor("#E4E4E7") else Color.parseColor("#27272A")

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            if (activeDialogRef?.get() === dialog) {
                activeDialogRef = null
                activeActivityRef = null
            }
        }

        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dpToPx(activity, 22f)
            val padV = dpToPx(activity, 22f)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(activity, 20f).toFloat()
                setColor(cardBg)
                setStroke(dpToPx(activity, 1f), cardBorder)
            }
        }

        val titleView = TextView(activity).apply {
            text = AppUiTranslator.tx("New Version Available", activity)
            setTextColor(titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.START
        }
        rootCard.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(activity, 8f)
            }
        )

        val messageView = TextView(activity).apply {
            text = AppUiTranslator.tx(
                "A newer version of this app is available on Google Play Store. Download the latest update for improvements and fixes.",
                activity
            )
            setTextColor(bodyColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.START
            setLineSpacing(dpToPx(activity, 3f).toFloat(), 1.0f)
        }
        rootCard.addView(
            messageView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(activity, 20f)
            }
        )

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val minTouchHeight = dpToPx(activity, 48f)

        val remindLaterBtn = TextView(activity).apply {
            text = AppUiTranslator.tx("Remind Later", activity)
            contentDescription = AppUiTranslator.tx("Remind later about app update", activity)
            setTextColor(secondaryBtnText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = minTouchHeight
            val padH = dpToPx(activity, 12f)
            setPadding(padH, 0, padH, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(activity, 12f).toFloat()
                setColor(secondaryBtnBg)
                setStroke(dpToPx(activity, 1f), secondaryBtnBorder)
            }
            setOnClickListener {
                dismissDialogQuietly(dialog)
            }
        }
        buttonRow.addView(
            remindLaterBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dpToPx(activity, 10f)
            }
        )

        val updateBtn = TextView(activity).apply {
            text = AppUiTranslator.tx("Update", activity)
            contentDescription = AppUiTranslator.tx("Download new version from Google Play Store", activity)
            setTextColor(primaryBtnText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = minTouchHeight
            val padH = dpToPx(activity, 12f)
            setPadding(padH, 0, padH, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(activity, 12f).toFloat()
                setColor(primaryBtnBg)
            }
            setOnClickListener {
                dismissDialogQuietly(dialog)
                PremiumUiHooks.openPlayStoreForUpdate(activity)
            }
        }
        buttonRow.addView(
            updateBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        rootCard.addView(
            buttonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        dialog.setContentView(rootCard)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = activity.resources.displayMetrics
            val shortEdge = minOf(dm.widthPixels, dm.heightPixels)
            val dialogWidth = (shortEdge * 0.86f).toInt().coerceAtMost(dpToPx(activity, 340f))
            setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }

        return dialog
    }

    private fun dismissActiveDialogQuietly() {
        val dlg = activeDialogRef?.get()
        activeDialogRef = null
        activeActivityRef = null
        if (dlg != null) {
            dismissDialogQuietly(dlg)
        }
    }

    private fun dismissDialogQuietly(dialog: Dialog) {
        try {
            if (dialog.isShowing) {
                dialog.dismiss()
            }
        } catch (_: Throwable) {
        }
    }

    private fun dpToPx(context: Context, dp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        ).toInt()
    }
}
