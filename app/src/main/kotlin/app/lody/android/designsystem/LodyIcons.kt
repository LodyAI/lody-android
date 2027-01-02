// Imported from Lody Mobile; maintained as platform-owned appearance code.

package app.lody.android.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Lucide-derived icons shared with iOS. Use with `Icon(LodyIcons.Inbox, contentDescription, tint = ...)`;
 * size with `Modifier.size(LodyIconSize.md)`.
 */
object LodyIcons {
    val Inbox: ImageVector by lazy {
        lodyIcon(
            "Inbox",
            "M22 12L16 12L14 15L10 15L8 12L2 12",
            "M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z",
        )
    }

    val Archive: ImageVector by lazy {
        lodyIcon(
            "Archive",
            "M3 3h18a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-18a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1Z",
            "M4 8v11a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8",
            "M10 12h4",
        )
    }

    /** Lucide `archive-restore`: Unarchive. */
    val ArchiveRestore: ImageVector by lazy {
        lodyIcon(
            "ArchiveRestore",
            "M12 13v8",
            "M20 8v11a2 2 0 0 1 -2 2h-2",
            "M4 8v11a2 2 0 0 0 2 2h2",
            "m9 16 3-3 3 3",
            "M2 4a1 1 0 0 1 1-1h18a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1H3a1 1 0 0 1 -1-1Z",
        )
    }

    val Session: ImageVector by lazy {
        lodyIcon(
            "Session",
            "M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z",
        )
    }

    /** Round Lody Bot mark for Bot navigation, avatars, and headers (Desktop #5547 `LodyBotIcon`). */
    val LodyBot: ImageVector by lazy {
        ImageVector.Builder(
            name = "Lody.LodyBot",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 836f,
            viewportHeight = 836f,
        ).apply {
            addGroup(translationX = -102f, translationY = -113f)
            addPath(
                pathData = addPathNodes(
                    "M676 801C664 799 657 797 644 792 631 788 609 777 604 774 599 769 597 764 597 756 597 746 602 738 611 734 619 731 624 732 639 739 664 750 679 754 696 754 708 754 715 753 724 748 736 742 744 731 749 715 751 705 751 681 748 666 733 590 691 516 626 450 585 410 544 380 497 357 448 332 395 318 352 318 315 318 293 331 287 356 282 376 287 401 304 437 308 444 310 452 311 454 312 465 305 475 294 479 285 481 278 479 271 473 265 467 250 438 244 419 238 400 237 392 237 372 237 355 237 351 239 343 246 313 262 292 292 267 376 201 478 172 579 187 706 206 809 291 849 411 862 449 867 484 867 526 867 580 858 627 836 679 825 707 805 743 790 762 773 782 750 797 724 801 713 804 688 803 676 801Z",
                ),
                fill = SolidColor(Color.Black),
            )
            addPath(
                pathData = addPathNodes("M202.4 691.4L386.8 501.8M254 816L511 548M390.2 849.5L572.8 659.8"),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 60f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            clearGroup()
        }.build()
    }

    val Sessions: ImageVector by lazy {
        lodyIcon(
            "Sessions",
            "M14 9a2 2 0 0 1-2 2H6l-4 4V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2z",
            "M18 9h2a2 2 0 0 1 2 2v11l-4-4h-6a2 2 0 0 1-2-2v-1",
        )
    }

    val Project: ImageVector by lazy {
        lodyIcon(
            "Project",
            "M9 20H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H20a2 2 0 0 1 2 2v5",
            "M11 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "M18 19c-2.8 0-5-2.2-5-5v8",
            "M18 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }

    val ProjectGroup: ImageVector by lazy {
        lodyIcon(
            "ProjectGroup",
            "M20 17a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3.9a2 2 0 0 1-1.69-.9l-.81-1.2a2 2 0 0 0-1.67-.9H8a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2Z",
            "M2 8v11a2 2 0 0 0 2 2h14",
        )
    }

    val Folder: ImageVector by lazy {
        lodyIcon(
            "Folder",
            "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z",
        )
    }

    /** Lucide `folder-plus`: iOS `folder.badge.plus`, browse/add a local folder or create a new remote folder. */
    val FolderPlus: ImageVector by lazy {
        lodyIcon(
            "FolderPlus",
            "M12 10v6",
            "M9 13h6",
            "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z",
        )
    }

    /** Lucide `folder-git-2`: a folder containing a Git repository. */
    val FolderGit: ImageVector by lazy {
        lodyIcon(
            "FolderGit",
            "M9 20H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H20a2 2 0 0 1 2 2v5",
            "M13 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
            "M15 19a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
            "M15 14v3",
            "M17 17h2a2 2 0 0 0 2-2v-1",
        )
    }
    val File: ImageVector by lazy {
        lodyIcon(
            "File",
            "M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z",
            "M14 2v4a2 2 0 0 0 2 2h4",
        )
    }

    val FileCode: ImageVector by lazy {
        lodyIcon(
            "FileCode",
            "M4 22h14a2 2 0 0 0 2-2V7l-5-5H6a2 2 0 0 0-2 2v4",
            "M14 2v4a2 2 0 0 0 2 2h4",
            "m5 12-3 3 3 3",
            "m9 18 3-3-3-3",
        )
    }

    /** Lucide `file-text`: Copy as Markdown. */
    val FileText: ImageVector by lazy {
        lodyIcon(
            "FileText",
            "M6 22a2 2 0 0 1 -2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1 -2 2z",
            "M14 2v5a1 1 0 0 0 1 1h5",
            "M10 9H8",
            "M16 13H8",
            "M16 17H8",
        )
    }

    val Search: ImageVector by lazy {
        lodyIcon(
            "Search",
            "m21 21-4.34-4.34",
            "M3 11a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z",
        )
    }

    val Settings: ImageVector by lazy {
        lodyIcon(
            "Settings",
            "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }

    val Compose: ImageVector by lazy {
        lodyIcon(
            "Compose",
            "M12 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7",
            "M18.375 2.625a1 1 0 0 1 3 3l-9.013 9.014a2 2 0 0 1-.853.505l-2.873.84a.5.5 0 0 1-.62-.62l.84-2.873a2 2 0 0 1 .506-.852z",
        )
    }

    val More: ImageVector by lazy {
        lodyIcon(
            "More",
            "M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M18 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M4 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
        )
    }

    val Filter: ImageVector by lazy {
        lodyIcon(
            "Filter",
            "M3 6h18",
            "M7 12h10",
            "M10 18h4",
        )
    }

    val Sort: ImageVector by lazy {
        lodyIcon(
            "Sort",
            "m21 16-4 4-4-4",
            "M17 20V4",
            "m3 8 4-4 4 4",
            "M7 4v16",
        )
    }

    /** Three-bar reorder handle matching iOS `line.3.horizontal`. */
    val Grip: ImageVector by lazy {
        lodyIcon(
            "Grip",
            "M4 7h16",
            "M4 12h16",
            "M4 17h16",
        )
    }

    val Plus: ImageVector by lazy {
        lodyIcon(
            "Plus",
            "M5 12h14",
            "M12 5v14",
        )
    }

    val Clock: ImageVector by lazy {
        lodyIcon(
            "Clock",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 6v6l4 2",
        )
    }

    /** Lucide `history`: closed conversations and anything that reopens a past state. */
    val History: ImageVector by lazy {
        lodyIcon(
            "History",
            "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0 -6.74 2.74L3 8",
            "M3 3v5h5",
            "M12 7v5l4 2",
        )
    }

    val Play: ImageVector by lazy {
        lodyIcon(
            "Play",
            "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z",
        )
    }

    /** iOS `safari`: the preview submenu's browser row. */
    val Compass: ImageVector by lazy {
        lodyIcon(
            "Compass",
            "M12 22a10 10 0 1 0 0-20a10 10 0 1 0 0 20Z",
            "m16.24 7.76-2.12 6.36-6.36 2.12 2.12-6.36z",
        )
    }

    /** iOS `chevron.down`: collapses a nested submenu back to its parent menu. */
    val ChevronDown: ImageVector by lazy {
        lodyIcon(
            "ChevronDown",
            "m6 9 6 6 6-6",
        )
    }

    /** iOS `play.rectangle`: a landscape screen with a play triangle, the remote preview row. */
    val PlayRectangle: ImageVector by lazy {
        lodyIcon(
            "PlayRectangle",
            "M3 6.5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v11a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2-2Z",
            "M10 9.4v5.2l4.4-2.6Z",
        )
    }

    val Pause: ImageVector by lazy {
        lodyIcon(
            "Pause",
            "M15 4h3a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z",
            "M6 4h3a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z",
        )
    }

    val Close: ImageVector by lazy {
        lodyIcon(
            "Close",
            "M18 6 6 18",
            "m6 6 12 12",
        )
    }

    val Check: ImageVector by lazy {
        lodyIcon(
            "Check",
            "M20 6 9 17l-5-5",
        )
    }

    /** iOS `checkmark.circle`: Settle. */

    val Back: ImageVector by lazy {
        lodyIcon(
            "Back",
            "m15 18-6-6 6-6",
        )
    }

    val Forward: ImageVector by lazy {
        lodyIcon(
            "Forward",
            "m9 18 6-6-6-6",
        )
    }

    val Expand: ImageVector by lazy {
        lodyIcon(
            "Expand",
            "m6 9 6 6 6-6",
        )
    }

    val Collapse: ImageVector by lazy {
        lodyIcon(
            "Collapse",
            "m18 15-6-6-6 6",
        )
    }

    val Send: ImageVector by lazy {
        lodyIcon(
            "Send",
            "m5 12 7-7 7 7",
            "M12 19V5",
        )
    }

    val Stop: ImageVector by lazy {
        lodyIcon(
            "Stop",
            "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2Z",
        )
    }

    /** Filled rounded square: the composer send button's Stop glyph (web's send → stop button). */
    val StopFilled: ImageVector by lazy {
        lodyIcon(
            "StopFilled",
            "M8 4h8a4 4 0 0 1 4 4v8a4 4 0 0 1 -4 4h-8a4 4 0 0 1 -4 -4v-8a4 4 0 0 1 4 -4Z",
            filled = true,
        )
    }

    val Attach: ImageVector by lazy {
        lodyIcon(
            "Attach",
            "m16 6-8.414 8.586a2 2 0 0 0 2.829 2.829l8.414-8.586a4 4 0 1 0-5.657-5.657l-8.379 8.551a6 6 0 1 0 8.485 8.485l8.379-8.551",
        )
    }

    /** Lucide `plug`: MCP server selection inside the composer `+` menu. */
    val Plug: ImageVector by lazy {
        lodyIcon(
            "Plug",
            "M12 22v-5",
            "M9 8V2",
            "M15 8V2",
            "M18 8v5a4 4 0 0 1-4 4h-4a4 4 0 0 1-4-4V8Z",
        )
    }

    val Image: ImageVector by lazy {
        lodyIcon(
            "Image",
            "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2Z",
            "M7 9a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
        )
    }

    val Mic: ImageVector by lazy {
        lodyIcon(
            "Mic",
            "M12 19v3",
            "M19 10v2a7 7 0 0 1-14 0v-2",
            "M12 2h0a3 3 0 0 1 3 3v7a3 3 0 0 1 -3 3h0a3 3 0 0 1 -3 -3v-7a3 3 0 0 1 3 -3Z",
        )
    }

    val AtSign: ImageVector by lazy {
        lodyIcon(
            "AtSign",
            "M8 12a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
            "M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8",
        )
    }

    val Copy: ImageVector by lazy {
        lodyIcon(
            "Copy",
            "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-10a2 2 0 0 1 2 -2Z",
            "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
        )
    }

    /** Lucide `quote`: a quoted message passage. */
    val Quote: ImageVector by lazy {
        lodyIcon(
            "Quote",
            "M16 3a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2 1 1 0 0 1 1 1v1a2 2 0 0 1-2 2 1 1 0 0 0-1 1v2a1 1 0 0 0 1 1 6 6 0 0 0 6-6V5a2 2 0 0 0-2-2z",
            "M5 3a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2 1 1 0 0 1 1 1v1a2 2 0 0 1-2 2 1 1 0 0 0-1 1v2a1 1 0 0 0 1 1 6 6 0 0 0 6-6V5a2 2 0 0 0-2-2z",
        )
    }

    val Edit: ImageVector by lazy {
        lodyIcon(
            "Edit",
            "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z",
            "m15 5 4 4",
        )
    }

    val Trash: ImageVector by lazy {
        lodyIcon(
            "Trash",
            "M3 6h18",
            "M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6",
            "M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2",
            "M10 11L10 17",
            "M14 11L14 17",
        )
    }

    /** iOS `trash`: the More menu's Delete icon, a plain can without Lucide's inner lines. */

    val Share: ImageVector by lazy {
        lodyIcon(
            "Share",
            "M12 2v13",
            "m16 6-4-4-4 4",
            "M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8",
        )
    }

    /** iOS `square.and.arrow.up`: Share, a taller open box than Lucide's tray. */

    val Download: ImageVector by lazy {
        lodyIcon(
            "Download",
            "M12 15V3",
            "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
            "m7 10 5 5 5-5",
        )
    }

    val Link: ImageVector by lazy {
        lodyIcon(
            "Link",
            "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71",
            "M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71",
        )
    }

    val ExternalLink: ImageVector by lazy {
        lodyIcon(
            "ExternalLink",
            "M15 3h6v6",
            "M10 14 21 3",
            "M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6",
        )
    }

    /** Lucide `maximize-2`: open a table or block full screen. */
    val Maximize: ImageVector by lazy {
        lodyIcon(
            "Maximize",
            "M15 3h6v6",
            "M9 21H3v-6",
            "M21 3l-7 7",
            "M3 21l7-7",
        )
    }

    val Refresh: ImageVector by lazy {
        lodyIcon(
            "Refresh",
            "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8",
            "M21 3v5h-5",
            "M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16",
            "M8 16H3v5",
        )
    }

    val Undo: ImageVector by lazy {
        lodyIcon(
            "Undo",
            "M9 14 4 9l5-5",
            "M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5a5.5 5.5 0 0 1-5.5 5.5H11",
        )
    }

    /** iOS `arrow.uturn.backward.circle`: Move to Focus. */

    val Star: ImageVector by lazy {
        lodyIcon(
            "Star",
            "M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.123 2.123 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.123 2.123 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.122 2.122 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.122 2.122 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.122 2.122 0 0 0 1.597-1.16z",
        )
    }

    val Pin: ImageVector by lazy {
        lodyIcon(
            "Pin",
            "M12 17v5",
            "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z",
        )
    }

    /** Lucide `pin-off`: unpinning Today from the regular-width split column. */
    val PinOff: ImageVector by lazy {
        lodyIcon(
            "PinOff",
            "M12 17v5",
            "M15 9.34V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H7.89",
            "m2 2 20 20",
            "M9 9v1.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h11",
        )
    }

    /** Lucide `panel-left` (iOS `sidebar.left`): toggles the regular-width Chats sidebar. */
    val PanelLeft: ImageVector by lazy {
        lodyIcon(
            "PanelLeft",
            "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z",
            "M9 3v18",
        )
    }

    val Bell: ImageVector by lazy {
        lodyIcon(
            "Bell",
            "M10.268 21a2 2 0 0 0 3.464 0",
            "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326",
        )
    }

    val Mail: ImageVector by lazy {
        lodyIcon(
            "Mail",
            "m22 7-8.991 5.727a2 2 0 0 1-2.009 0L2 7",
            "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z",
        )
    }

    val ArrowLeft: ImageVector by lazy {
        lodyIcon(
            "ArrowLeft",
            "m12 19-7-7 7-7",
            "M19 12H5",
        )
    }

    val ArrowRight: ImageVector by lazy {
        lodyIcon(
            "ArrowRight",
            "M5 12h14",
            "m12 5 7 7-7 7",
        )
    }

    val ArrowUpRight: ImageVector by lazy {
        lodyIcon(
            "ArrowUpRight",
            "M7 7h10v10",
            "M7 17 17 7",
        )
    }

    val ArrowUpToLine: ImageVector by lazy {
        lodyIcon(
            "ArrowUpToLine",
            "M5 3h14",
            "m18 13-6-6-6 6",
            "M12 7v14",
        )
    }

    val ArrowDown: ImageVector by lazy {
        lodyIcon(
            "ArrowDown",
            "M12 5v14",
            "m19 12-7 7-7-7",
        )
    }

    val EyeOff: ImageVector by lazy {
        lodyIcon(
            "EyeOff",
            "M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49",
            "M14.084 14.158a3 3 0 0 1-4.242-4.242",
            "M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143",
            "m2 2 20 20",
        )
    }

    val Eye: ImageVector by lazy {
        lodyIcon(
            "Eye",
            "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }

    val Lock: ImageVector by lazy {
        lodyIcon(
            "Lock",
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-7a2 2 0 0 1 2 -2Z",
            "M7 11V7a5 5 0 0 1 10 0v4",
        )
    }

    /** Lucide `key-round`: API keys and provider sign-in. */
    val Key: ImageVector by lazy {
        lodyIcon(
            "Key",
            "M2.586 17.414A2 2 0 0 0 2 18.828V21a1 1 0 0 0 1 1h3a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h1a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h.172a2 2 0 0 0 1.414-.586l.814-.814a6.5 6.5 0 1 0-4-4z",
            "M16.5 7.5a.5.5 0 1 0 0-1a.5.5 0 1 0 0 1Z",
        )
    }

    /** Lucide `cpu`: models and agent capabilities. */
    val Cpu: ImageVector by lazy {
        lodyIcon(
            "Cpu",
            "M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z",
            "M9 9h6v6H9Z",
            "M15 2v2",
            "M15 20v2",
            "M2 15h2",
            "M2 9h2",
            "M20 15h2",
            "M20 9h2",
            "M9 2v2",
            "M9 20v2",
        )
    }

    /** Lucide `memory-stick`: RAM telemetry dial. */
    val MemoryStick: ImageVector by lazy {
        lodyIcon(
            "MemoryStick",
            "M6 19v-3",
            "M10 19v-3",
            "M14 19v-3",
            "M18 19v-3",
            "M8 11V9",
            "M16 11V9",
            "M12 11V9",
            "M2 15h20",
            "M2 7a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v1.1a2 2 0 0 0 0 3.837V17a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-5.1a2 2 0 0 0 0-3.837Z",
        )
    }

    /** Lucide `hard-drive`: disk telemetry dial. */
    val HardDrive: ImageVector by lazy {
        lodyIcon(
            "HardDrive",
            "M22 12H2",
            "M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z",
            "M6 16h.01",
            "M10 16h.01",
        )
    }

    val User: ImageVector by lazy {
        lodyIcon(
            "User",
            "M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2",
            "M8 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }

    val Users: ImageVector by lazy {
        lodyIcon(
            "Users",
            "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
            "M16 3.128a4 4 0 0 1 0 7.744",
            "M22 21v-2a4 4 0 0 0-3-3.87",
            "M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }

    /** Lucide `user-check`: Change owner. */
    val UserCheck: ImageVector by lazy {
        lodyIcon(
            "UserCheck",
            "m16 11 2 2 4-4",
            "M16 21v-2a4 4 0 0 0 -4-4H6a4 4 0 0 0 -4 4v2",
            "M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }

    /** iOS `person.crop.circle.badge.checkmark`: Change owner, as the More menu presents it. */

    val Agent: ImageVector by lazy {
        lodyIcon(
            "Agent",
            "M12 8V4H8",
            "M6 8h12a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-12a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2Z",
            "M2 14h2",
            "M20 14h2",
            "M15 13v2",
            "M9 13v2",
        )
    }

    val Sparkles: ImageVector by lazy {
        lodyIcon(
            "Sparkles",
            "M9.937 15.5A2 2 0 0 0 8.5 14.063l-6.135-1.582a.5.5 0 0 1 0-.962L8.5 9.936A2 2 0 0 0 9.937 8.5l1.582-6.135a.5.5 0 0 1 .963 0L14.063 8.5A2 2 0 0 0 15.5 9.937l6.135 1.581a.5.5 0 0 1 0 .964L15.5 14.063a2 2 0 0 0-1.437 1.437l-1.582 6.135a.5.5 0 0 1-.963 0z",
            "M20 3v4",
            "M22 5h-4",
            "M4 17v2",
            "M5 18H3",
        )
    }

    val Terminal: ImageVector by lazy {
        lodyIcon(
            "Terminal",
            "M12 19h8",
            "m4 17 6-6-6-6",
        )
    }

    val Machine: ImageVector by lazy {
        lodyIcon(
            "Machine",
            "M18 5a2 2 0 0 1 2 2v8.526a2 2 0 0 0 .212.897l1.068 2.127a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45l1.068-2.127A2 2 0 0 0 4 15.526V7a2 2 0 0 1 2-2z",
            "M20.054 15.987H3.946",
        )
    }

    val Desktop: ImageVector by lazy {
        lodyIcon(
            "Desktop",
            "M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-10a2 2 0 0 1 2 -2Z",
            "M8 21L16 21",
            "M12 17L12 21",
        )
    }

    /** An iPhone with its top notch and home indicator, matching SF Symbols `iphone` on the preview rows. */
    val Iphone: ImageVector by lazy {
        lodyIcon(
            "Iphone",
            "M17 2H7a2 2 0 0 0 -2 2v16a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2V4a2 2 0 0 0 -2 -2Z",
            "M10 4.5h4",
            "M10 19.5h4",
        )
    }

    /** An Android phone with its punch-hole camera, matching SF Symbols `smartphone`. */
    val AndroidPhone: ImageVector by lazy {
        lodyIcon(
            "AndroidPhone",
            "M17 2H7a2 2 0 0 0 -2 2v16a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2V4a2 2 0 0 0 -2 -2Z",
            "M12 5h.01",
        )
    }

    val Server: ImageVector by lazy {
        lodyIcon(
            "Server",
            "M4 2h16a2 2 0 0 1 2 2v4a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-4a2 2 0 0 1 2 -2Z",
            "M4 14h16a2 2 0 0 1 2 2v4a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-4a2 2 0 0 1 2 -2Z",
            "M6 6L6.01 6",
            "M6 18L6.01 18",
        )
    }

    /** Lucide `activity`: a heartbeat trace (Machines › Ping). */
    val Activity: ImageVector by lazy {
        lodyIcon(
            "Activity",
            "M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36a.25.25 0 0 1-.48 0L9.24 2.18a.25.25 0 0 0-.48 0l-2.35 8.36A2 2 0 0 1 4.49 12H2",
        )
    }

    /** Lucide `chart-no-axes-combined`: Settings › AI Usage, as on desktop. */
    val ChartNoAxesCombined: ImageVector by lazy {
        lodyIcon(
            "ChartNoAxesCombined",
            "M12 16v5",
            "M16 14v7",
            "M20 10v11",
            "m22 3-8.646 8.646a.5.5 0 0 1-.708 0L9.354 8.354a.5.5 0 0 0-.708 0L2 15",
            "M4 18v3",
            "M8 14v7",
        )
    }

    /** Lucide `wifi-off`: a list that could not load. */
    val WifiOff: ImageVector by lazy {
        lodyIcon(
            "WifiOff",
            "M12 20h.01",
            "M8.5 16.429a5 5 0 0 1 7 0",
            "M5 12.859a10 10 0 0 1 5.17-2.69",
            "M19 12.859a10 10 0 0 0-2.007-1.523",
            "M2 8.82a15 15 0 0 1 4.177-2.643",
            "M22 8.82a15 15 0 0 0-11.288-3.764",
            "m2 2 20 20",
        )
    }

    val Cloud: ImageVector by lazy {
        lodyIcon(
            "Cloud",
            "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z",
        )
    }

    val Branch: ImageVector by lazy {
        lodyIcon(
            "Branch",
            "M6 3L6 15",
            "M15 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M18 9a9 9 0 0 1-9 9",
        )
    }

    val Commit: ImageVector by lazy {
        lodyIcon(
            "Commit",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 12L9 12",
            "M15 12L21 12",
        )
    }

    val PullRequest: ImageVector by lazy {
        lodyIcon(
            "PullRequest",
            "M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M13 6h3a2 2 0 0 1 2 2v7",
            "M6 9L6 21",
            strokeWidth = 2.25f,
        )
    }

    val PullRequestClosed: ImageVector by lazy {
        lodyIcon(
            "PullRequestClosed",
            "M3 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M6 9v12",
            "m21 3-6 6",
            "m21 9-6-6",
            "M18 11.5V15",
            "M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            strokeWidth = 2.25f,
        )
    }

    val PullRequestDraft: ImageVector by lazy {
        lodyIcon(
            "PullRequestDraft",
            "M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M18 6V5",
            "M18 11v-1",
            "M6 9L6 21",
            strokeWidth = 2.25f,
        )
    }

    /**
     * Web `GitMergeQueueIcon`: GitHub Primer `git-merge-queue` on Lucide's 24 grid, two filled
     * dots and a stroked ring, so it sits under the CI verdict cutout like the other PR marks.
     */
    val MergeQueue: ImageVector by lazy {
        ImageVector.Builder(
            name = "Lody.MergeQueue",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (dot in listOf("M2.75 5a2.25 2.25 0 1 0 4.5 0a2.25 2.25 0 1 0 -4.5 0Z", "M8.25 10.5a2.25 2.25 0 1 0 4.5 0a2.25 2.25 0 1 0 -4.5 0Z")) {
                addPath(pathData = addPathNodes(dot), fill = SolidColor(Color.Black))
            }
            addPath(
                pathData = addPathNodes("M14 17.5a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.25f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val Github: ImageVector by lazy {
        lodyIcon(
            "Github",
            "M15 22v-4a4.8 4.8 0 0 0-1-3.5c3 0 6-2 6-5.5.08-1.25-.27-2.48-1-3.5.28-1.15.28-2.35 0-3.5 0 0-1 0-3 1.5-2.64-.5-5.36-.5-8 0C6 2 5 2 5 2c-.3 1.15-.3 2.35 0 3.5A5.403 5.403 0 0 0 4 9c0 3.5 3 5.5 6 5.5-.39.49-.68 1.05-.85 1.65-.17.6-.22 1.23-.15 1.85v4",
            "M9 18c-4.51 2-5-2-7-2",
        )
    }

    val Gitlab: ImageVector by lazy {
        lodyIcon(
            "Gitlab",
            "m22 13.29-3.33-10a.42.42 0 0 0-.14-.18.38.38 0 0 0-.22-.11.39.39 0 0 0-.23.07.42.42 0 0 0-.14.18l-2.26 6.67H8.32L6.1 3.26a.42.42 0 0 0-.1-.18.38.38 0 0 0-.26-.08.39.39 0 0 0-.23.07.42.42 0 0 0-.14.18L2 13.29a.74.74 0 0 0 .27.83L12 21l9.69-6.88a.71.71 0 0 0 .31-.83Z",
        )
    }

    val Hand: ImageVector by lazy {
        lodyIcon(
            "Hand",
            "M18 11V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2",
            "M14 10V4a2 2 0 0 0-2-2a2 2 0 0 0-2 2v2",
            "M10 10.5V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2v8",
            "M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15",
        )
    }

    /** Lucide `fold-vertical`: squash and merge. */
    val Squash: ImageVector by lazy {
        lodyIcon(
            "Squash",
            "M12 22v-6", "M12 8V2", "M4 12H2", "M10 12H8", "M16 12h-2", "M22 12h-2",
            "m15 19-3-3-3 3", "m15 5-3 3-3-3",
        )
    }

    /** Lucide `layers`: rebase and merge. */
    val Rebase: ImageVector by lazy {
        lodyIcon(
            "Rebase",
            "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83Z",
            "m22 17.65-9.17 4.16a2 2 0 0 1-1.66 0L2 17.65",
            "m22 12.65-9.17 4.16a2 2 0 0 1-1.66 0L2 12.65",
        )
    }

    val Merge: ImageVector by lazy {
        lodyIcon(
            "Merge",
            "M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M6 21V9a9 9 0 0 0 9 9",
            strokeWidth = 2.25f,
        )
    }

    /** Lucide `file-diff`: a changed file and the turn / workspace diff rows. */
    val FileDiff: ImageVector by lazy {
        lodyIcon(
            "FileDiff",
            "M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z",
            "M9 10h6",
            "M12 13V7",
            "M9 17h6",
        )
    }

    /** iOS `plus.forwardslash.minus`: the More menu's Workspace Changes row. */
    val WorkspaceChanges: ImageVector by lazy {
        lodyIcon(
            "WorkspaceChanges",
            "M2.5 6h6",
            "M5.5 3v6",
            "M3 21L21 3",
            "M15.5 18h6",
        )
    }

    /** iOS `doc.on.doc`: two folded documents, the More menu's Copy submenu. */
    val Docs: ImageVector by lazy {
        lodyIcon(
            "Docs",
            "M9 2h5l5 5v9a1.5 1.5 0 0 1-1.5 1.5H14",
            "M14 2v3a1 1 0 0 0 1 1h4",
            "M10 7H5.5A1.5 1.5 0 0 0 4 8.5v12A1.5 1.5 0 0 0 5.5 22h7a1.5 1.5 0 0 0 1.5-1.5V11Z",
            "M10 7v3a1 1 0 0 0 1 1h4",
        )
    }

    /** Lucide `wrap-text`: the diff's wrapped-line setting. */
    val TextWrap: ImageVector by lazy {
        lodyIcon(
            "TextWrap",
            "M3 6h18",
            "M3 12h15a3 3 0 1 1 0 6h-4",
            "m16 16-2 2 2 2",
            "M3 18h7",
        )
    }

    /** Lucide `move-horizontal`: the diff's source-width, horizontally scrollable setting. */
    val MoveHorizontal: ImageVector by lazy {
        lodyIcon(
            "MoveHorizontal",
            "m18 8 4 4-4 4",
            "m6 8-4 4 4 4",
            "M2 12h20",
        )
    }

    val StateIdle: ImageVector by lazy {
        lodyIcon(
            "StateIdle",
            "M10.1 2.182a10 10 0 0 1 3.8 0",
            "M13.9 21.818a10 10 0 0 1-3.8 0",
            "M17.609 3.721a10 10 0 0 1 2.69 2.7",
            "M2.182 13.9a10 10 0 0 1 0-3.8",
            "M20.279 17.609a10 10 0 0 1-2.7 2.69",
            "M21.818 10.1a10 10 0 0 1 0 3.8",
            "M3.721 6.391a10 10 0 0 1 2.7-2.69",
            "M6.391 20.279a10 10 0 0 1-2.69-2.7",
        )
    }

    val StateRunning: ImageVector by lazy {
        lodyIcon(
            "StateRunning",
            "M21 12a9 9 0 1 1-6.219-8.56",
        )
    }

    val StateWaiting: ImageVector by lazy {
        lodyIcon(
            "StateWaiting",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M10 15L10 9",
            "M14 15L14 9",
        )
    }

    val StateDone: ImageVector by lazy {
        lodyIcon(
            "StateDone",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "m9 12 2 2 4-4",
        )
    }

    val StateFailed: ImageVector by lazy {
        lodyIcon(
            "StateFailed",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "m15 9-6 6",
            "m9 9 6 6",
        )
    }

    val Alert: ImageVector by lazy {
        lodyIcon(
            "Alert",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 8L12 12",
            "M12 16L12.01 16",
        )
    }

    val Info: ImageVector by lazy {
        lodyIcon(
            "Info",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 16v-4",
            "M12 8h.01",
        )
    }

    val Sun: ImageVector by lazy {
        lodyIcon(
            "Sun",
            "M8 12a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
            "M12 2v2",
            "M12 20v2",
            "m4.93 4.93 1.41 1.41",
            "m17.66 17.66 1.41 1.41",
            "M2 12h2",
            "M20 12h2",
            "m6.34 17.66-1.41 1.41",
            "m19.07 4.93-1.41 1.41",
        )
    }

    val Moon: ImageVector by lazy {
        lodyIcon(
            "Moon",
            "M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z",
        )
    }

    val LogOut: ImageVector by lazy {
        lodyIcon(
            "LogOut",
            "m16 17 5-5-5-5",
            "M21 12H9",
            "M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4",
        )
    }

    val PermissionWarning: ImageVector by lazy {
        lodyIcon(
            "PermissionWarning",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "M12 8v4",
            "M12 16h.01",
        )
    }

    val PermissionPlan: ImageVector by lazy {
        lodyIcon(
            "PermissionPlan",
            "m16.24 7.76-1.804 5.411a2 2 0 0 1-1.265 1.265L7.76 16.24l1.804-5.411a2 2 0 0 1 1.265-1.265z",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
        )
    }

    val PermissionDefault: ImageVector by lazy {
        lodyIcon(
            "PermissionDefault",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
        )
    }

    val CalendarArrowUp: ImageVector by lazy {
        lodyIcon(
            "CalendarArrowUp",
            "m14 18 4-4 4 4",
            "M16 2v4",
            "M18 22v-8",
            "M21 11V6a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h9",
            "M3 10h18",
            "M8 2v4",
        )
    }

    /** Lucide `calendar-days`: Today daily notes tab and calendar entry (matching iOS). */
    val CalendarDays: ImageVector by lazy {
        lodyIcon(
            "CalendarDays",
            "M8 2v4",
            "M16 2v4",
            "M5 4h14a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2Z",
            "M3 10h18",
            "M8 14h.01",
            "M12 14h.01",
            "M16 14h.01",
            "M8 18h.01",
            "M12 18h.01",
            "M16 18h.01",
        )
    }

    /** Lucide `calendar-plus`: Add conversation to Today. */
    val CalendarPlus: ImageVector by lazy {
        lodyIcon(
            "CalendarPlus",
            "M16 19h6",
            "M16 2v4",
            "M19 16v6",
            "M21 12.598V6a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h8.5",
            "M3 10h18",
            "M8 2v4",
        )
    }

    /** iOS `calendar.badge.plus`: Add to Today, with the badge the native menu draws. */

    val Redo: ImageVector by lazy {
        lodyIcon(
            "Redo",
            "m15 14 5-5-5-5",
            "M20 9H9.5A5.5 5.5 0 0 0 4 14.5A5.5 5.5 0 0 0 9.5 20H13",
        )
    }

    val IndentIncrease: ImageVector by lazy {
        lodyIcon(
            "IndentIncrease",
            "M21 12H11",
            "M21 18H11",
            "M21 6H11",
            "m3 8 4 4-4 4",
        )
    }

    val IndentDecrease: ImageVector by lazy {
        lodyIcon(
            "IndentDecrease",
            "M21 12H11",
            "M21 18H11",
            "M21 6H11",
            "m7 8-4 4 4 4",
        )
    }

    val ListTodo: ImageVector by lazy {
        lodyIcon(
            "ListTodo",
            "M4 5h4a1 1 0 0 1 1 1v4a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1v-4a1 1 0 0 1 1 -1Z",
            "m3 17 2 2 4-4",
            "M13 6h8",
            "M13 12h8",
            "M13 18h8",
        )
    }

    val ArrowUp: ImageVector by lazy {
        lodyIcon(
            "ArrowUp",
            "m5 12 7-7 7 7",
            "M12 19V5",
        )
    }

    val CornerDownLeft: ImageVector by lazy {
        lodyIcon(
            "CornerDownLeft",
            "M20 4v7a4 4 0 0 1-4 4H4",
            "m9 10-5 5 5 5",
        )
    }

    val CornerLeftUp: ImageVector by lazy {
        lodyIcon(
            "CornerLeftUp",
            "M14 9 9 4 4 9",
            "M20 20h-7a4 4 0 0 1-4-4V4",
        )
    }

    val Maximize2: ImageVector by lazy {
        lodyIcon(
            "Maximize2",
            "M15 3h6v6",
            "m21 3-7 7",
            "m3 21 7-7",
            "M9 21H3v-6",
        )
    }

    val ListChecks: ImageVector by lazy {
        lodyIcon(
            "ListChecks",
            "m3 17 2 2 4-4",
            "m3 7 2 2 4-4",
            "M13 6h8",
            "M13 12h8",
            "M13 18h8",
        )
    }

    /** Lucide `ban`: iOS `nosign`, items excluded from diagnostics exports. */
    val Ban: ImageVector by lazy {
        lodyIcon(
            "Ban",
            "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20Z",
            "m4.9 4.9 14.2 14.2",
        )
    }

    val MailOpen: ImageVector by lazy {
        lodyIcon(
            "MailOpen",
            "M21.2 8.4c.5.38.8.97.8 1.6v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V10a2 2 0 0 1 .8-1.6l8-6a2 2 0 0 1 2.4 0l8 6Z",
            "m22 10-8.97 5.7a1.94 1.94 0 0 1-2.06 0L2 10",
        )
    }

    val all: List<Pair<String, ImageVector>> by lazy {
        listOf(
            "inbox" to Inbox,
            "archive" to Archive,
            "session" to Session,
            "sessions" to Sessions,
            "project" to Project,
            "projectGroup" to ProjectGroup,
            "folder" to Folder,
            "folderPlus" to FolderPlus,
            "folderGit" to FolderGit,
            "file" to File,
            "fileCode" to FileCode,
            "search" to Search,
            "settings" to Settings,
            "compose" to Compose,
            "more" to More,
            "filter" to Filter,
            "sort" to Sort,
            "plus" to Plus,
            "clock" to Clock,
            "play" to Play,
            "pause" to Pause,
            "close" to Close,
            "check" to Check,
            "back" to Back,
            "forward" to Forward,
            "expand" to Expand,
            "collapse" to Collapse,
            "send" to Send,
            "stop" to Stop,
            "attach" to Attach,
            "plug" to Plug,
            "image" to Image,
            "mic" to Mic,
            "atSign" to AtSign,
            "copy" to Copy,
            "edit" to Edit,
            "quote" to Quote,
            "trash" to Trash,
            "share" to Share,
            "link" to Link,
            "externalLink" to ExternalLink,
            "maximize" to Maximize,
            "refresh" to Refresh,
            "undo" to Undo,
            "star" to Star,
            "pin" to Pin,
            "pinOff" to PinOff,
            "panelLeft" to PanelLeft,
            "bell" to Bell,
            "eye" to Eye,
            "eyeOff" to EyeOff,
            "mail" to Mail,
            "arrowLeft" to ArrowLeft,
            "arrowRight" to ArrowRight,
            "lock" to Lock,
            "user" to User,
            "users" to Users,
            "agent" to Agent,
            "sparkles" to Sparkles,
            "terminal" to Terminal,
            "machine" to Machine,
            "desktop" to Desktop,
            "server" to Server,
            "cloud" to Cloud,
            "branch" to Branch,
            "commit" to Commit,
            "pullRequest" to PullRequest,
            "pullRequestClosed" to PullRequestClosed,
            "pullRequestDraft" to PullRequestDraft,
            "mergeQueue" to MergeQueue,
            "github" to Github,
            "hand" to Hand,
            "merge" to Merge,
            "workspaceChanges" to WorkspaceChanges,
            "docs" to Docs,
            "playRectangle" to PlayRectangle,
            "textWrap" to TextWrap,
            "moveHorizontal" to MoveHorizontal,
            "stateIdle" to StateIdle,
            "stateRunning" to StateRunning,
            "stateWaiting" to StateWaiting,
            "stateDone" to StateDone,
            "stateFailed" to StateFailed,
            "alert" to Alert,
            "info" to Info,
            "sun" to Sun,
            "moon" to Moon,
            "logOut" to LogOut,
            "permissionWarning" to PermissionWarning,
            "permissionPlan" to PermissionPlan,
            "permissionDefault" to PermissionDefault,
            "calendarDays" to CalendarDays,
            "calendarPlus" to CalendarPlus,
            "redo" to Redo,
            "indentIncrease" to IndentIncrease,
            "indentDecrease" to IndentDecrease,
            "listTodo" to ListTodo,
            "arrowUp" to ArrowUp,
            "cornerDownLeft" to CornerDownLeft,
            "cornerLeftUp" to CornerLeftUp,
            "maximize2" to Maximize2,
            "listChecks" to ListChecks,
            "ban" to Ban,
            "mailOpen" to MailOpen,
        )
    }
}

private fun lodyIcon(
    name: String,
    vararg paths: String,
    strokeWidth: Float = 1.75f,
    filled: Boolean = false,
): ImageVector =
    ImageVector.Builder(
        name = "Lody.$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        for (d in paths) {
            addPath(
                pathData = addPathNodes(d),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = if (filled) null else SolidColor(Color.Black),
                strokeLineWidth = if (filled) 0f else strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()
