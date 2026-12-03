package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.lody.android.chat.RenameSessionDialog
import app.lody.android.chat.RenameSessionTarget
import app.lody.android.chat.SessionTitleRegeneration
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.GeneratedSessionTitleResult

/**
 * Debug-only offline preview of [RenameSessionDialog] (enabled or offline via `offline` boolean extra).
 *
 * adb shell am start -n app.lody.android/app.lody.android.diagnostics.RenameSessionProbeActivity
 */
class RenameSessionProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val offline = intent.getBooleanExtra("offline", false)
        setContent {
            LodyTheme {
                Box(Modifier.fillMaxSize().background(LodyTheme.colors.bgBase)) {
                    RenameSessionDialog(
                        target = RenameSessionTarget(
                            id = "preview-rename",
                            title = "Refactor title regeneration flow",
                            machineId = "preview-mac",
                            archived = false,
                        ),
                        machineOnline = !offline,
                        machineCapabilities = mapOf(SessionTitleRegeneration.CAPABILITY to 1),
                        onGenerateTitle = { GeneratedSessionTitleResult.Ready("AI title regeneration across all clients") },
                        onDismiss = { finish() },
                        onSave = {},
                    )
                }
            }
        }
    }
}
