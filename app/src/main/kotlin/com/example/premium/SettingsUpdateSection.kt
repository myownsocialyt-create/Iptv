package com.example.premium

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.app.Activity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.flow.StateFlow

@Composable
fun RenderSettingsCheckUpdatesSection() {
    val context = LocalContext.current
    AppUiTranslator.rememberLanguageCode()
    AppUiTranslator.syncFromContext(context)

    val installedVersion = remember(context) {
        PlayStoreUpdatePrompt.getInstalledVersionNamePublic(context)
    }

    val isDarkUi = rememberEffectiveSettingsDarkMode(context)

    val appColors = remember(isDarkUi) {
        readThemeAppColors(isDarkUi)
    }

    val containerColor = if (isDarkUi) Color(0xFF141414) else Color(0xFFF8FAFC)
    val borderColor = extractColorField(
        appColors,
        "border",
        if (isDarkUi) Color(0xFF27272A) else Color(0xFFE2E8F0)
    )
    val textPrimary = extractColorField(
        appColors,
        "textPrimary",
        if (isDarkUi) Color.White else Color(0xFF111827)
    )
    val textSecondary = extractColorField(
        appColors,
        "textSecondary",
        if (isDarkUi) Color(0xFFA1A1AA) else Color(0xFF52525B)
    )
    val accentRed = Color(0xFFE50914)

    var isChecking by remember { mutableStateOf(false) }
    var dialogResult by remember { mutableStateOf<PlayStoreUpdatePrompt.ManualCheckResult?>(null) }

    val triggerManualCheck = {
        if (!isChecking) {
            isChecking = true
            PlayStoreUpdatePrompt.checkUpdatesManually(context) { result ->
                isChecking = false
                dialogResult = result
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_check_updates_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(accentRed.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = AppUiTranslator.t("App Updates"),
                        tint = accentRed,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = AppUiTranslator.t("App Updates"),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${AppUiTranslator.t("Installed Version")}: v$installedVersion",
                        fontSize = 12.sp,
                        color = textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (isDarkUi) Color(0x2AE50914) else Color(0x14E50914))
                        .border(1.dp, accentRed.copy(alpha = 0.45f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "v$installedVersion",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentRed
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = AppUiTranslator.t(
                    "Check Google Play Store for the latest version, new features, and performance improvements."
                ),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = textSecondary
            )

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = triggerManualCheck,
                enabled = !isChecking,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_check_updates_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentRed,
                    contentColor = Color.White,
                    disabledContainerColor = accentRed.copy(alpha = 0.65f),
                    disabledContentColor = Color.White.copy(alpha = 0.9f)
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
            ) {
                if (isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = AppUiTranslator.t("Checking for updates..."),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = AppUiTranslator.t("Check for Updates"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    val activeResult = dialogResult
    if (activeResult != null) {
        UpdateCheckResultDialog(
            result = activeResult,
            isDarkUi = isDarkUi,
            onDismiss = { dialogResult = null },
            onUpdateNow = {
                dialogResult = null
                PremiumUiHooks.openPlayStoreForUpdate(context)
            },
            onRetry = {
                dialogResult = null
                triggerManualCheck()
            }
        )
    }

    val biddingStatus by AdBiddingManager.status.collectAsState()
    if (biddingStatus.privacyOptionsRequired) {
        Spacer(modifier = Modifier.height(12.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("section_ad_privacy_options_card"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = containerColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(accentRed.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = AppUiTranslator.t("Ad Privacy Options"),
                            tint = accentRed,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = AppUiTranslator.t("Ad Privacy Options"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = AppUiTranslator.t("Manage your ad consent preferences."),
                            fontSize = 12.sp,
                            color = textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = {
                        val hostActivity = unwrapActivityFromContext(context)
                        if (hostActivity != null) {
                            AdBiddingManager.showPrivacyOptionsForm(hostActivity)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_ad_privacy_options_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, borderColor)
                ) {
                    Text(
                        text = AppUiTranslator.t("Manage Privacy Preferences"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                }
            }
        }
    }
}

private fun unwrapActivityFromContext(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity && !current.isFinishing && !current.isDestroyed) {
            return current
        }
        current = current.baseContext
    }
    return null
}

@Composable
private fun UpdateCheckResultDialog(
    result: PlayStoreUpdatePrompt.ManualCheckResult,
    isDarkUi: Boolean,
    onDismiss: () -> Unit,
    onUpdateNow: () -> Unit,
    onRetry: () -> Unit
) {
    val cardBg = if (isDarkUi) Color(0xFF18181B) else Color.White
    val borderColor = if (isDarkUi) Color(0xFF2E2E36) else Color(0xFFE4E4E7)
    val textPrimary = if (isDarkUi) Color.White else Color(0xFF111827)
    val textSecondary = if (isDarkUi) Color(0xFFB4B4BC) else Color(0xFF52525B)
    val panelBg = if (isDarkUi) Color(0xFF202026) else Color(0xFFF4F6FA)
    val accentRed = Color(0xFFE50914)
    val warningAmber = Color(0xFFF59E0B)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 380.dp)
                .testTag("update_check_result_dialog"),
            shape = RoundedCornerShape(22.dp),
            color = cardBg,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when (result) {
                    is PlayStoreUpdatePrompt.ManualCheckResult.UpToDate -> {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(accentRed.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = AppUiTranslator.t("You're on the Latest Version"),
                                tint = accentRed,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = AppUiTranslator.t("You're on the Latest Version"),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(accentRed.copy(alpha = 0.14f))
                                .border(1.dp, accentRed.copy(alpha = 0.35f), RoundedCornerShape(50))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "v${result.installedVersion} • ${AppUiTranslator.t("Up to Date")}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentRed
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = AppUiTranslator.t(
                                "You already have the latest version installed. No new update is available right now."
                            ),
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        Button(
                            onClick = onDismiss,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("update_latest_ok_button"),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accentRed,
                                contentColor = Color.White
                            )
                        ) {
                            Text(
                                text = AppUiTranslator.t("OK"),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    is PlayStoreUpdatePrompt.ManualCheckResult.UpdateAvailable -> {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(accentRed.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SystemUpdate,
                                contentDescription = AppUiTranslator.t("New Version Available"),
                                tint = accentRed,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = AppUiTranslator.t("New Version Available"),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        val versionBadgeText = if (result.availableVersionName.isNotBlank()) {
                            "v${result.installedVersion}  →  v${result.availableVersionName}"
                        } else {
                            AppUiTranslator.t("New Update on Google Play")
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(accentRed.copy(alpha = 0.14f))
                                .border(1.dp, accentRed.copy(alpha = 0.38f), RoundedCornerShape(50))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = versionBadgeText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = accentRed
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = AppUiTranslator.t(
                                "A new version is available on Google Play Store! Update now to unlock:"
                            ),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(panelBg)
                                .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            UpdateBenefitRow(
                                icon = Icons.Filled.Star,
                                iconTint = accentRed,
                                text = AppUiTranslator.t("New features & enhanced streaming experience"),
                                textColor = textPrimary
                            )
                            UpdateBenefitRow(
                                icon = Icons.Filled.HighQuality,
                                iconTint = accentRed,
                                text = AppUiTranslator.t("Faster playback & smoother performance"),
                                textColor = textPrimary
                            )
                            UpdateBenefitRow(
                                icon = Icons.Filled.CheckCircle,
                                iconTint = accentRed,
                                text = AppUiTranslator.t("Important stability improvements & bug fixes"),
                                textColor = textPrimary
                            )
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_available_later_button"),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, borderColor),
                                contentPadding = PaddingValues(horizontal = 12.dp)
                            ) {
                                Text(
                                    text = AppUiTranslator.t("Later"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = onUpdateNow,
                                modifier = Modifier
                                    .weight(1.35f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_available_now_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accentRed,
                                    contentColor = Color.White
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = AppUiTranslator.t("Update Now"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    is PlayStoreUpdatePrompt.ManualCheckResult.CheckFailed -> {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(warningAmber.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.WifiOff,
                                contentDescription = AppUiTranslator.t("Unable to Check Updates"),
                                tint = warningAmber,
                                modifier = Modifier.size(28.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = AppUiTranslator.t("Unable to Check Updates"),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = AppUiTranslator.t(
                                "Could not reach Google Play Store. Please check your internet connection and try again."
                            ),
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_error_close_button"),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, borderColor)
                            ) {
                                Text(
                                    text = AppUiTranslator.t("Close"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimary
                                )
                            }

                            Button(
                                onClick = onRetry,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("update_error_retry_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accentRed,
                                    contentColor = Color.White
                                )
                            ) {
                                Text(
                                    text = AppUiTranslator.t("Retry"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBenefitRow(
    icon: ImageVector,
    iconTint: Color,
    text: String,
    textColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = textColor
        )
    }
}

@Composable
private fun rememberEffectiveSettingsDarkMode(context: Context): Boolean {
    val systemInDark = isSystemInDarkTheme()
    val viewModel = remember(context) { findSettingsViewModel(context) }
    val themeFlow = remember(viewModel) {
        try {
            viewModel?.javaClass?.getMethod("getCurrentThemeMode")?.invoke(viewModel) as? StateFlow<*>
        } catch (_: Throwable) {
            null
        }
    }
    val vmThemeState = themeFlow?.collectAsState()
    val vmKey = vmThemeState?.value?.let { modeObj ->
        try {
            (modeObj.javaClass.getMethod("getKey").invoke(modeObj) as? String)?.lowercase()
                ?: modeObj.toString().lowercase()
        } catch (_: Throwable) {
            modeObj.toString().lowercase()
        }
    }

    val prefsKey = remember(vmKey) {
        try {
            context.getSharedPreferences("hypnotix_prefs", Context.MODE_PRIVATE)
                .getString("app_theme_mode", "system")?.lowercase() ?: "system"
        } catch (_: Throwable) {
            "system"
        }
    }

    return when (vmKey ?: prefsKey) {
        "dark" -> true
        "light" -> false
        else -> systemInDark
    }
}

private fun findSettingsViewModel(context: Context): Any? {
    return try {
        var cur: Context? = context
        var owner: ViewModelStoreOwner? = null
        var steps = 0
        while (cur != null && steps < 10) {
            if (cur is ViewModelStoreOwner) {
                owner = cur
                break
            }
            cur = (cur as? ContextWrapper)?.baseContext
            steps++
        }
        val validOwner = owner ?: return null
        val vmClass = Class.forName("com.example.ui.viewmodel.MainViewModel").asSubclass(androidx.lifecycle.ViewModel::class.java)
        ViewModelProvider(validOwner)[vmClass]
    } catch (_: Throwable) {
        null
    }
}

private fun readThemeAppColors(isDark: Boolean): Any? {
    return try {
        val themeKtCls = Class.forName("com.example.ui.theme.ThemeKt")
        val getterName = if (isDark) "getDarkAppColors" else "getLightAppColors"
        themeKtCls.getMethod(getterName).invoke(null)
    } catch (_: Throwable) {
        null
    }
}

private fun extractColorField(appColorsObj: Any?, fieldName: String, fallback: Color): Color {
    if (appColorsObj == null) return fallback
    return try {
        val f = appColorsObj.javaClass.getDeclaredField(fieldName)
        f.isAccessible = true
        val raw = f.get(appColorsObj) as? Long ?: return fallback
        Color(raw.toULong())
    } catch (_: Throwable) {
        fallback
    }
}
