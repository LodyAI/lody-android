package app.lody.android.e2ee.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.R
import app.lody.android.runtime.rust.UniFfiMobileClientFactory
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.rememberLodyBackdrop

/**
 * Shared pushed-page chrome for E2EE screens following `LodyGlass` and `LodyGlassForms` rules:
 * - Opaque grouped page bar for [LodyGlassPageHeader] (with `LocalLodyBackdrop` cleared inside header)
 * - Backdrop source recorded on scrolling body via `lodyBackdropSource(backdrop)`
 */
@Composable
internal fun E2eeGlassPage(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
    pageColor: Color = LodyTheme.colors.bgGrouped,
    snackbarHostState: SnackbarHostState? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val backdrop = rememberLodyBackdrop(pageColor)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Scaffold(
        containerColor = pageColor,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(snackbarHostState)
            }
        },
        topBar = {
            LodyGlassPageHeader(
                title = title,
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
                backEnabled = backEnabled,
                trailing = trailing,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(pageColor)
                    .lodyBackdropSource(backdrop),
            ) {
                content(
                    PaddingValues(
                        top = padding.calculateTopPadding() + LodySpacing.md,
                        bottom = padding.calculateBottomPadding() + navBottom + LodySpacing.xxl,
                    ),
                )
            }
        }
    }
}

/**
 * Floating glass confirmation dialog built on [lodyFloatingSurface] and [LodyGlassCapsuleButton].
 * Never uses Material `AlertDialog`.
 */
@Composable
internal fun E2eeGlassConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String = stringResource(R.string.settings_agent_cancel),
    destructive: Boolean = true,
    confirmEnabled: Boolean = true,
    loading: Boolean = false,
    confirmTag: String? = null,
    dismissTag: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    Dialog(
        onDismissRequest = { if (!loading) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (!loading) onDismiss() },
                    )
                    .padding(horizontal = LodySpacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier
                        .widthIn(max = 360.dp)
                        .fillMaxWidth()
                        .lodyFloatingSurface(
                            shape = shape,
                            elevation = LodyElevations.lg,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .padding(LodySpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary)
                    Text(message, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                    Spacer(Modifier.height(LodySpacing.xs))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyGlassCapsuleButton(
                            text = dismissLabel,
                            onClick = onDismiss,
                            enabled = !loading,
                            modifier = Modifier
                                .weight(1f)
                                .then(if (dismissTag != null) Modifier.testTag(dismissTag) else Modifier),
                        )
                        LodyGlassCapsuleButton(
                            text = confirmLabel,
                            onClick = onConfirm,
                            enabled = confirmEnabled,
                            loading = loading,
                            role = if (destructive) LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                            modifier = Modifier
                                .weight(1f)
                                .then(if (confirmTag != null) Modifier.testTag(confirmTag) else Modifier),
                        )
                    }
                }
            }
        }
    }
}

internal data class QrScanLauncherHandle(
    val available: Boolean,
    val launch: () -> Boolean,
)

/**
 * Best-effort QR scanner launcher backed by external ZXing/system scanner activity when installed.
 * Returns `available = false` cleanly when no scanner activity exists so screens fall back to
 * clipboard/manual entry without crashing.
 */
@Composable
internal fun rememberQrScanLauncher(onScanned: (String) -> Unit): QrScanLauncherHandle {
    val context = LocalContext.current
    val scanIntent = remember {
        Intent("com.google.zxing.client.android.SCAN").apply {
            putExtra("SCAN_MODE", "QR_CODE_MODE")
        }
    }
    val canResolve = remember(context) {
        runCatching {
            scanIntent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val content = res.data?.getStringExtra("SCAN_RESULT")
                ?: res.data?.dataString
            if (!content.isNullOrBlank()) {
                onScanned(content)
            }
        }
    }
    return remember(canResolve, launcher) {
        QrScanLauncherHandle(
            available = canResolve,
            launch = {
                if (!canResolve) {
                    false
                } else {
                    runCatching {
                        launcher.launch(scanIntent)
                        true
                    }.getOrDefault(false)
                }
            },
        )
    }
}

/** Maps runtime/E2EE error codes to human-readable localized strings. */
@Composable
internal fun e2eeErrorMessage(code: String?): String {
    return when (code?.lowercase()) {
        UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE ->
            stringResource(R.string.workspace_e2ee_native_unavailable)
        "e2ee_runtime_unavailable" -> stringResource(
            if (!UniFfiMobileClientFactory.isNativeLibraryAvailable()) {
                R.string.workspace_e2ee_native_unavailable
            } else {
                R.string.e2ee_error_runtime_unavailable
            },
        )
        "e2ee_recovery_prf_unavailable" -> stringResource(R.string.e2ee_recovery_prf_unavailable_message)
        "last_method", "e2ee_recovery_last_method" -> stringResource(R.string.e2ee_recovery_last_method_blocked)
        "invalid_password", "e2ee_invalid_password" -> stringResource(R.string.e2ee_recovery_password_invalid)
        "invalid_recovery_file", "e2ee_invalid_recovery_file" -> stringResource(R.string.e2ee_recovery_file_invalid)
        "invalid_offer_code", "e2ee_invalid_offer_code" -> stringResource(R.string.e2ee_machines_offer_invalid)
        "free_workspace_limit_reached" -> stringResource(R.string.workspace_create_free_limit_generic)
        "e2ee_passkey_cancelled" -> stringResource(R.string.e2ee_recovery_passkey_cancelled)
        else -> stringResource(R.string.e2ee_error_generic)
    }
}
