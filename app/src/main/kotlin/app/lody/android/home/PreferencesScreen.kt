package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.LodyApplication
import app.lody.android.cloud.UsageSharingPreferenceService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.notifications.canPostPromotedLiveUpdates
import java.util.Locale

internal fun formatDisplayLanguage(locale: Locale): String {
    if (locale.language.equals("zh", ignoreCase = true)) {
        val traditional = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO")
        return if (traditional) "繁體中文" else "简体中文"
    }
    return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
}

/**
 * iOS `PreferencesController`: language and notifications open the system's own pages for this
 * app, then the chat's queued-message behaviour. No hint copy and no group label on notifications.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreferencesScreen(accountId: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as? LodyApplication
    val lifecycleOwner = LocalLifecycleOwner.current
    val locale = LocalConfiguration.current.locales[0]
    var behavior by remember { mutableStateOf(AppPreferences.queuedMessageBehavior(context)) }
    var liveActivitiesEnabled by remember { mutableStateOf(AppPreferences.liveActivitiesEnabled(context)) }
    var sealedLockScreen by remember { mutableStateOf(AppPreferences.sealedLockScreenContent(context)) }
    var promotedAllowed by remember { mutableStateOf(canPostPromotedLiveUpdates(context)) }
    var menu by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                promotedAllowed = canPostPromotedLiveUpdates(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val open = { intent: Intent ->
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Unit
    }
    Scaffold(containerColor = LodyTheme.colors.bgBase, topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back)) }
            Text(stringResource(R.string.settings_preferences), Modifier.weight(1f), style = LodyTheme.typography.headline, color = LodyTheme.colors.textPrimary)
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            // iOS #2575: General holds Language and Notifications; Chat Behavior follows. Android has
            // no alternate app icon, so there is no Appearance group.
            item {
                SettingsGroup(stringResource(R.string.preferences_general)) {
                    val language = formatDisplayLanguage(locale)
                    SettingsLine(stringResource(R.string.preferences_language), LodyIcons.Info, language, onClick = {
                        open(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                            Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        else Intent(Settings.ACTION_LOCALE_SETTINGS))
                    })
                    SettingsLine(stringResource(R.string.preferences_notifications), LodyIcons.Bell, onClick = {
                        open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    })
                    val showPromotionAction = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && liveActivitiesEnabled && !promotedAllowed
                    SettingsLine(
                        title = stringResource(R.string.preferences_live_activities),
                        icon = LodyIcons.Activity,
                        subtitle = if (showPromotionAction) stringResource(R.string.preferences_live_activities_promote_hint) else null,
                        onClick = if (showPromotionAction) ({
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                                open(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                            }
                        }) else null,
                        trailing = {
                            Switch(
                                checked = liveActivitiesEnabled,
                                onCheckedChange = { enabled ->
                                    liveActivitiesEnabled = enabled
                                    AppPreferences.saveLiveActivitiesEnabled(context, enabled)
                                    app?.liveActivities?.onPreferenceChanged(enabled)
                                },
                            )
                        },
                    )
                    SettingsLine(
                        title = stringResource(R.string.preferences_sealed_lock_screen),
                        icon = LodyIcons.Bell,
                        trailing = {
                            Switch(
                                checked = sealedLockScreen,
                                onCheckedChange = { enabled ->
                                    sealedLockScreen = enabled
                                    AppPreferences.saveSealedLockScreenContent(context, enabled)
                                },
                            )
                        },
                    )
                    if (accountId != null) key(accountId) { UsageSharingPreference(accountId) }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.preferences_chat)) {
                    Box {
                        SettingsLine(stringResource(R.string.preferences_queued), LodyIcons.Send, onClick = { menu = true }, trailing = {
                            Text(stringResource(if (behavior == AppPreferences.GUIDE) R.string.preferences_queued_guide else R.string.preferences_queued_queue),
                                style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary)
                        })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.align(Alignment.CenterEnd)) {
                            listOf(AppPreferences.QUEUE to R.string.preferences_queued_queue, AppPreferences.GUIDE to R.string.preferences_queued_guide).forEach { (value, label) ->
                                DropdownMenuItem(text = { Text(stringResource(label)) }, trailingIcon = {
                                    if (value == behavior) Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm))
                                }, onClick = {
                                    menu = false
                                    behavior = value
                                    AppPreferences.saveQueuedMessageBehavior(context, value)
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageSharingPreference(accountId: String) {
    val app = LocalContext.current.applicationContext as LodyApplication
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val service = remember { UsageSharingPreferenceService() }
    suspend fun sync(next: Boolean?) {
        if (busy) return
        busy = true
        failed = false
        try {
            val value = app.account.withVerifiedIdentity(accountId) { credential -> service.update(credential, next) }
            enabled = value
            app.telemetry.applyPreference(accountId, value)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; enabled = null }
        finally { busy = false }
    }
    LaunchedEffect(accountId) { sync(null) }
    SettingsLine(stringResource(R.string.preferences_usage_sharing), LodyIcons.Info,
        subtitle = if (failed) stringResource(R.string.preferences_sharing_retry) else null,
        onClick = if (failed) ({ scope.launch { sync(null) }; Unit }) else null,
        trailing = { enabled?.let { value -> Switch(checked = value, enabled = !busy, onCheckedChange = { scope.launch { sync(it) } }) } })
}
