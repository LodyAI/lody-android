package app.lody.android.chat.genui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyIcons

/**
 * Maps the Lucide kebab-case icon vocabulary accepted by GenUI (`<Icon name="..." />`) to
 * Compose [ImageVector]s, reusing [LodyIcons] wherever present and providing Lucide 24×24
 * stroke icons for the remaining catalog entries. Also folds deprecated Lucide aliases
 * (`x-circle` -> `circle-x`, `check-circle` -> `circle-check`, etc.) matching Web & iOS.
 */
internal object GenuiIconRegistry {
    private val Minus: ImageVector by lazy { lucide("Minus", "M5 12h14") }
    private val TriangleAlert: ImageVector by lazy {
        lucide(
            "TriangleAlert",
            "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3",
            "M12 9v4",
            "M12 17h.01",
        )
    }
    private val Upload: ImageVector by lazy {
        lucide(
            "Upload",
            "M12 3v12",
            "m17 8-5-5-5 5",
            "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
        )
    }
    private val Unlock: ImageVector by lazy {
        lucide(
            "Unlock",
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2Z",
            "M7 11V7a5 5 0 0 1 9.9-1",
        )
    }
    private val Database: ImageVector by lazy {
        lucide(
            "Database",
            "M3 5a9 3 0 1 0 18 0a9 3 0 1 0-18 0Z",
            "M3 5v14a9 3 0 0 0 18 0V5",
            "M3 12a9 3 0 0 0 18 0",
        )
    }
    private val Globe: ImageVector by lazy {
        lucide(
            "Globe",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0-20 0Z",
            "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20",
            "M2 12h20",
        )
    }
    private val Code: ImageVector by lazy {
        lucide("Code", "m18 16 4-4-4-4", "m6 8-4 4 4 4", "m14.5 4-5 16")
    }
    private val RotateCw: ImageVector by lazy {
        lucide(
            "RotateCw",
            "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8",
            "M21 3v5h-5",
        )
    }
    private val RotateCcw: ImageVector by lazy {
        lucide(
            "RotateCcw",
            "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8",
            "M3 3v5h5",
        )
    }
    private val Heart: ImageVector by lazy {
        lucide(
            "Heart",
            "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z",
        )
    }
    private val Zap: ImageVector by lazy {
        lucide("Zap", "M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z")
    }
    private val ShieldCheck: ImageVector by lazy {
        lucide(
            "ShieldCheck",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "m9 12 2 2 4-4",
        )
    }
    private val Wifi: ImageVector by lazy {
        lucide(
            "Wifi",
            "M12 20h.01",
            "M2 8.82a15 15 0 0 1 20 0",
            "M5 12.859a10 10 0 0 1 14 0",
            "M8.5 16.429a5 5 0 0 1 7 0",
        )
    }
    private val ListIcon: ImageVector by lazy {
        lucide(
            "List",
            "M3 12h.01",
            "M3 18h.01",
            "M3 6h.01",
            "M8 12h13",
            "M8 18h13",
            "M8 6h13",
        )
    }
    private val LayoutGrid: ImageVector by lazy {
        lucide(
            "LayoutGrid",
            "M4 3h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Z",
            "M14 3h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Z",
            "M14 13h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1Z",
            "M4 13h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1Z",
        )
    }
    private val PackageIcon: ImageVector by lazy {
        lucide(
            "Package",
            "M11 21.73a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73z",
            "M12 22V12",
            "m3.3 7 7.703 4.734a2 2 0 0 0 1.994 0L20.7 7",
            "m7.5 4.27 9 5.15",
        )
    }
    private val CircleIcon: ImageVector by lazy {
        lucide("Circle", "M2 12a10 10 0 1 0 20 0a10 10 0 1 0-20 0Z")
    }
    private val DotIcon: ImageVector by lazy {
        lucide("Dot", "M11 12a1 1 0 1 0 2 0a1 1 0 1 0-2 0Z")
    }
    private val Rocket: ImageVector by lazy {
        lucide(
            "Rocket",
            "M4.5 16.5c-1.5 1.26-2 5-2 5s3.74-.5 5-2c.71-.84.7-2.13-.09-2.91a2.18 2.18 0 0 0-2.91-.09z",
            "m12 15-3-3a22 22 0 0 1 2-3.95A12.88 12.88 0 0 1 22 2c0 2.72-.78 7.5-6 11a22.35 22.35 0 0 1-4 2z",
            "M9 12H4s.55-3.03 2-4c1.62-1.08 5 0 5 0",
            "M12 15v5s3.03-.55 4-2c1.08-1.62 0-5 0-5",
        )
    }
    private val SlidersHorizontal: ImageVector by lazy {
        lucide(
            "SlidersHorizontal",
            "M21 4h-7",
            "M10 4H3",
            "M21 12h-9",
            "M8 12H3",
            "M21 20h-5",
            "M12 20H3",
            "M14 2v4",
            "M8 10v4",
            "M16 18v4",
        )
    }
    private val ToggleLeft: ImageVector by lazy {
        lucide(
            "ToggleLeft",
            "M8 6h8a6 6 0 0 1 0 12H8a6 6 0 0 1 0-12Z",
            "M6 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0Z",
        )
    }
    private val Tablet: ImageVector by lazy {
        lucide(
            "Tablet",
            "M6 2h12a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2Z",
            "M12 18h.01",
        )
    }
    private val Printer: ImageVector by lazy {
        lucide(
            "Printer",
            "M6 18H4a2 2 0 0 1-2-2v-5a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2h-2",
            "M6 9V3a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v6",
            "M7 14h10a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1Z",
        )
    }
    private val Wrench: ImageVector by lazy {
        lucide(
            "Wrench",
            "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z",
        )
    }
    private val Hammer: ImageVector by lazy {
        lucide(
            "Hammer",
            "m15 12-8.373 8.373a1 1 0 1 1-3-3L12 9",
            "m18 15 4-4",
            "m21.5 11.5-1.914-1.914A2 2 0 0 1 19 8.172V7l-2.26-2.26a6 6 0 0 0-4.202-1.756L9 2.96l.92.82A6.18 6.18 0 0 1 12 8.4V10l2 2h1.172a2 2 0 0 1 1.414.586L18.5 14.5",
        )
    }
    private val BookOpen: ImageVector by lazy {
        lucide(
            "BookOpen",
            "M12 7v14",
            "M3 18a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h5a4 4 0 0 1 4 4 4 4 0 0 1 4-4h5a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-6a3 3 0 0 0-3 3 3 3 0 0 0-3-3z",
        )
    }
    private val Flag: ImageVector by lazy {
        lucide("Flag", "M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1z", "M4 22v-7")
    }
    private val Tag: ImageVector by lazy {
        lucide(
            "Tag",
            "M12.586 2.586A2 2 0 0 0 11.172 2H4a2 2 0 0 0-2 2v7.172a2 2 0 0 0 .586 1.414l8.704 8.704a2.426 2.426 0 0 0 3.42 0l6.58-6.58a2.426 2.426 0 0 0 0-3.42z",
            "M7 7.5a.5.5 0 1 0 1 0a.5.5 0 1 0-1 0Z",
        )
    }
    private val Hash: ImageVector by lazy {
        lucide("Hash", "M4 9h16", "M4 15h16", "M10 3L8 21", "M16 3l-2 18")
    }
    private val DollarSign: ImageVector by lazy {
        lucide("DollarSign", "M12 2v20", "M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6")
    }
    private val TrendingUp: ImageVector by lazy {
        lucide("TrendingUp", "m22 7-8.5 8.5-5-5L2 17", "M16 7h6v6")
    }
    private val TrendingDown: ImageVector by lazy {
        lucide("TrendingDown", "m22 17-8.5-8.5-5 5L2 7", "M16 17h6v-6")
    }
    private val Gauge: ImageVector by lazy {
        lucide("Gauge", "m12 14 4-4", "M3.34 19a10 10 0 1 1 17.32 0")
    }
    private val BarChart: ImageVector by lazy {
        lucide("BarChart", "M12 20V10", "M18 20V4", "M6 20v-4")
    }
    private val PieChart: ImageVector by lazy {
        lucide(
            "PieChart",
            "M21 12c.552 0 1.005-.449.95-.998a10 10 0 0 0-8.953-8.951c-.55-.055-.998.398-.998.95v8a1 1 0 0 0 1 1z",
            "M21.21 15.89A10 10 0 1 1 8 2.83",
        )
    }

    private val icons: Map<String, () -> ImageVector> = mapOf(
        "check" to { LodyIcons.Check },
        "x" to { LodyIcons.Close },
        "close" to { LodyIcons.Close },
        "circle-check" to { LodyIcons.StateDone },
        "check-circle" to { LodyIcons.StateDone },
        "circle-x" to { LodyIcons.StateFailed },
        "x-circle" to { LodyIcons.StateFailed },
        "circle-alert" to { LodyIcons.Alert },
        "alert-circle" to { LodyIcons.Alert },
        "triangle-alert" to { TriangleAlert },
        "alert-triangle" to { TriangleAlert },
        "info" to { LodyIcons.Info },
        "search" to { LodyIcons.Search },
        "copy" to { LodyIcons.Copy },
        "download" to { LodyIcons.Download },
        "upload" to { Upload },
        "external-link" to { LodyIcons.ExternalLink },
        "link" to { LodyIcons.Link },
        "settings" to { LodyIcons.Settings },
        "trash" to { LodyIcons.Trash },
        "trash-2" to { LodyIcons.Trash },
        "edit" to { LodyIcons.Edit },
        "pencil" to { LodyIcons.Edit },
        "plus" to { LodyIcons.Plus },
        "minus" to { Minus },
        "arrow-right" to { LodyIcons.ArrowRight },
        "arrow-left" to { LodyIcons.ArrowLeft },
        "arrow-up" to { LodyIcons.ArrowUp },
        "arrow-down" to { LodyIcons.ArrowDown },
        "chevron-right" to { LodyIcons.Forward },
        "chevron-left" to { LodyIcons.Back },
        "chevron-up" to { LodyIcons.Collapse },
        "chevron-down" to { LodyIcons.Expand },
        "clock" to { LodyIcons.Clock },
        "calendar" to { LodyIcons.CalendarDays },
        "calendar-days" to { LodyIcons.CalendarDays },
        "user" to { LodyIcons.User },
        "users" to { LodyIcons.Users },
        "lock" to { LodyIcons.Lock },
        "unlock" to { Unlock },
        "eye" to { LodyIcons.Eye },
        "eye-off" to { LodyIcons.EyeOff },
        "server" to { LodyIcons.Server },
        "database" to { Database },
        "hard-drive" to { LodyIcons.HardDrive },
        "cloud" to { LodyIcons.Cloud },
        "globe" to { Globe },
        "terminal" to { LodyIcons.Terminal },
        "code" to { Code },
        "file" to { LodyIcons.File },
        "file-text" to { LodyIcons.FileText },
        "file-code" to { LodyIcons.FileCode },
        "folder" to { LodyIcons.Folder },
        "image" to { LodyIcons.Image },
        "play" to { LodyIcons.Play },
        "pause" to { LodyIcons.Pause },
        "stop" to { LodyIcons.Stop },
        "refresh-cw" to { LodyIcons.Refresh },
        "refresh-ccw" to { RotateCcw },
        "rotate-cw" to { RotateCw },
        "rotate-ccw" to { RotateCcw },
        "star" to { LodyIcons.Star },
        "heart" to { Heart },
        "zap" to { Zap },
        "bolt" to { Zap },
        "shield" to { LodyIcons.PermissionDefault },
        "shield-check" to { ShieldCheck },
        "cpu" to { LodyIcons.Cpu },
        "wifi" to { Wifi },
        "wifi-off" to { LodyIcons.WifiOff },
        "bell" to { LodyIcons.Bell },
        "mail" to { LodyIcons.Mail },
        "message-square" to { LodyIcons.Session },
        "filter" to { LodyIcons.Filter },
        "list" to { ListIcon },
        "layout-grid" to { LayoutGrid },
        "grid" to { LayoutGrid },
        "layers" to { LodyIcons.Rebase },
        "package" to { PackageIcon },
        "git-branch" to { LodyIcons.Branch },
        "git-commit" to { LodyIcons.Commit },
        "git-pull-request" to { LodyIcons.PullRequest },
        "key" to { LodyIcons.Key },
        "sun" to { LodyIcons.Sun },
        "moon" to { LodyIcons.Moon },
        "circle" to { CircleIcon },
        "dot" to { DotIcon },
        "loader" to { LodyIcons.StateRunning },
        "loader-circle" to { LodyIcons.StateRunning },
        "rocket" to { Rocket },
        "send" to { LodyIcons.Send },
        "sparkles" to { LodyIcons.Sparkles },
        "sliders-horizontal" to { SlidersHorizontal },
        "sliders" to { SlidersHorizontal },
        "toggle-left" to { ToggleLeft },
        "monitor" to { LodyIcons.Desktop },
        "smartphone" to { LodyIcons.AndroidPhone },
        "tablet" to { Tablet },
        "printer" to { Printer },
        "wrench" to { Wrench },
        "hammer" to { Hammer },
        "book" to { BookOpen },
        "book-open" to { BookOpen },
        "flag" to { Flag },
        "tag" to { Tag },
        "hash" to { Hash },
        "at-sign" to { LodyIcons.AtSign },
        "dollar-sign" to { DollarSign },
        "trending-up" to { TrendingUp },
        "trending-down" to { TrendingDown },
        "activity" to { LodyIcons.Activity },
        "gauge" to { Gauge },
        "bar-chart" to { BarChart },
        "chart-bar" to { BarChart },
        "pie-chart" to { PieChart },
        "chart-pie" to { PieChart },
    )

    fun resolve(name: String): ImageVector? {
        val key = name.trim().lowercase()
        if (key.isEmpty()) return null
        icons[key]?.let { return it() }
        val parts = key.split('-').filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val rotated = (parts.drop(1) + parts.first()).joinToString("-")
            icons[rotated]?.let { return it() }
            val swapped = (listOf(parts.last()) + parts.dropLast(1)).joinToString("-")
            icons[swapped]?.let { return it() }
        }
        return null
    }

    private fun lucide(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = "Genui.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (d in paths) {
                addPath(
                    pathData = addPathNodes(d),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
