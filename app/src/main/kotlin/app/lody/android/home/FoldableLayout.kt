// Adaptive foldable & tablet layout geometry, aligned with iOS Duo (`LodyHomeLayout`,
// `LodyFoldHost`, `PinnedTodayLayout`, and `HomeController` column coordination).
package app.lody.android.home

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Orientation of a physical display fold / hinge. */
enum class HingeOrientation { Vertical, Horizontal }

/** Window-relative hinge bounds and fold state projected from Jetpack WindowManager. */
@Immutable
data class HingeGeometry(
    val orientation: HingeOrientation,
    val halfOpened: Boolean,
    val isSeparating: Boolean,
    val boundsLeftDp: Float,
    val boundsTopDp: Float,
    val boundsRightDp: Float,
    val boundsBottomDp: Float,
) {
    val widthDp: Float get() = max(0f, boundsRightDp - boundsLeftDp)
    val heightDp: Float get() = max(0f, boundsBottomDp - boundsTopDp)
}

/**
 * The four adaptive layout modes matching iOS Duo (`LodyHomeLayout.swift`):
 * - [Compact]: folded outer screen or phone (`widthDp < 600dp`), single-column with bottom tab bar.
 * - [Regular.Tall]: regular-width portrait (`widthDp >= 600dp`, `widthDp < heightDp`, non-book),
 *   overlay sidebar drawer and bottom-sheet detail panels.
 * - [Regular.Wide]: regular-width landscape (`widthDp >= 600dp`, `widthDp >= heightDp`), side-by-side
 *   Chats sidebar + Main detail (and Inspector column / optional Pinned Today column).
 * - [Regular.Book]: regular-width vertical half-opened hinge, snapping two panes cleanly across the
 *   crease (`Chats | Detail`, or `Detail | Inspector` with Chats in a floating popover).
 */
@Immutable
sealed interface LodyHomeLayout {
    val isRegular: Boolean get() = this is Regular
    val showsInspectorColumn: Boolean get() = this is Regular.Wide || this is Regular.Book

    data object Compact : LodyHomeLayout

    sealed interface Regular : LodyHomeLayout {
        val allowsPinnedToday: Boolean get() = this !is Book

        @Immutable
        data class Tall(val drawerWidthDp: Float) : Regular

        @Immutable
        data class Wide(
            val sidebarWidthDp: Float,
            val inspectorWidthDp: Float,
        ) : Regular

        @Immutable
        data class Book(
            val leadingWidthDp: Float,
            val hingeGapDp: Float,
            val trailingWidthDp: Float,
        ) : Regular
    }

    companion object {
        /** Material 3 Medium/Expanded regular-width threshold (matches unfolded foldables & tablets). */
        const val REGULAR_MIN_WIDTH_DP = 600f
        /** Minimum width each side of a vertical hinge must offer to enter [Regular.Book] posture. */
        const val MIN_BOOK_PANE_WIDTH_DP = 280f
        /** Matches iOS `split.preferredPrimaryColumnWidth = 320`. */
        const val PREFERRED_SIDEBAR_DP = 320f
        const val MIN_SIDEBAR_DP = 280f
        const val MAX_SIDEBAR_FRACTION = 0.42f
        /** Matches iOS `split.preferredInspectorColumnWidthFraction = 0.45`. */
        const val PREFERRED_INSPECTOR_FRACTION = 0.45f
        const val MIN_INSPECTOR_DP = 320f
        const val MIN_MAIN_BESIDE_INSPECTOR_DP = 340f

        fun resolve(widthDp: Float, heightDp: Float, hinge: HingeGeometry?): LodyHomeLayout {
            if (widthDp < REGULAR_MIN_WIDTH_DP || widthDp <= 0f || heightDp <= 0f) return Compact
            if (
                hinge != null &&
                hinge.orientation == HingeOrientation.Vertical &&
                hinge.halfOpened &&
                hinge.boundsLeftDp >= MIN_BOOK_PANE_WIDTH_DP &&
                (widthDp - hinge.boundsRightDp) >= MIN_BOOK_PANE_WIDTH_DP
            ) {
                return Regular.Book(
                    leadingWidthDp = hinge.boundsLeftDp,
                    hingeGapDp = hinge.widthDp,
                    trailingWidthDp = widthDp - hinge.boundsRightDp,
                )
            }
            val sidebarWidth = sidebarWidthDp(widthDp)
            return if (widthDp < heightDp) {
                Regular.Tall(drawerWidthDp = sidebarWidth)
            } else {
                Regular.Wide(
                    sidebarWidthDp = sidebarWidth,
                    inspectorWidthDp = inspectorWidthDp(widthDp),
                )
            }
        }

        private fun sidebarWidthDp(windowWidthDp: Float): Float {
            val capped = min(PREFERRED_SIDEBAR_DP, windowWidthDp * MAX_SIDEBAR_FRACTION)
            return max(min(MIN_SIDEBAR_DP, windowWidthDp), capped).roundToInt().toFloat()
        }

        private fun inspectorWidthDp(windowWidthDp: Float): Float {
            val maxAllowed = max(MIN_INSPECTOR_DP, windowWidthDp - MIN_MAIN_BESIDE_INSPECTOR_DP)
            return (windowWidthDp * PREFERRED_INSPECTOR_FRACTION)
                .coerceIn(min(MIN_INSPECTOR_DP, windowWidthDp), maxAllowed)
                .roundToInt()
                .toFloat()
        }
    }
}

/** Upper / lower pane heights for a horizontal half-open (tabletop) fold in conversations. */
@Immutable
data class TabletopDivision(
    val topHeightDp: Float,
    val hingeHeightDp: Float,
    val bottomHeightDp: Float,
) {
    companion object {
        const val MIN_TOP_HEIGHT_DP = 180f
        const val MIN_BOTTOM_HEIGHT_DP = 140f

        fun resolve(windowHeightDp: Float, hinge: HingeGeometry?): TabletopDivision? {
            if (hinge == null || windowHeightDp <= 0f) return null
            if (hinge.orientation != HingeOrientation.Horizontal) return null
            if (!hinge.halfOpened && !hinge.isSeparating) return null
            val top = hinge.boundsTopDp.coerceAtLeast(0f)
            val bottom = (windowHeightDp - hinge.boundsBottomDp).coerceAtLeast(0f)
            if (top < MIN_TOP_HEIGHT_DP || bottom < MIN_BOTTOM_HEIGHT_DP) return null
            return TabletopDivision(
                topHeightDp = top,
                hingeHeightDp = hinge.heightDp,
                bottomHeightDp = bottom,
            )
        }
    }
}

/** How the overlay sidebar renders when no inline sidebar column is mounted. */
@Immutable
sealed interface OverlaySidebar {
    val open: Boolean

    @Immutable
    data class Drawer(val widthDp: Float, override val open: Boolean) : OverlaySidebar

    @Immutable
    data class BookPopover(override val open: Boolean) : OverlaySidebar
}

/** Which sidebar state the header toggle button mutates. */
enum class SidebarToggleMode { Inline, Overlay }

/**
 * Type-safe column plan for regular-width layouts (`Tall`, `Wide`, `Book`), making illegal
 * combinations (`inlineSidebar && overlaySidebar`, `inlineSidebar && inlineInspector`, or
 * invoking the split shell in `Compact`) unrepresentable by construction.
 */
@Immutable
sealed interface RegularColumnPlan {
    val detailWidthDp: Float
    val overlaySidebar: OverlaySidebar?
    val toggleMode: SidebarToggleMode?
    val inlineSidebar: Boolean get() = this is SidebarAndDetail
    val inlineInspector: Boolean get() = this is DetailAndInspector
    val sidebarCurrentlyShown: Boolean get() = inlineSidebar || overlaySidebar?.open == true

    @Immutable
    data class SingleDetail(
        override val detailWidthDp: Float,
        override val overlaySidebar: OverlaySidebar.Drawer,
        override val toggleMode: SidebarToggleMode,
    ) : RegularColumnPlan

    @Immutable
    data class SidebarAndDetail(
        val sidebarWidthDp: Float,
        val dividerGapDp: Float,
        override val detailWidthDp: Float,
        override val toggleMode: SidebarToggleMode?,
    ) : RegularColumnPlan {
        override val overlaySidebar: OverlaySidebar? = null
    }

    @Immutable
    data class DetailAndInspector(
        override val detailWidthDp: Float,
        val dividerGapDp: Float,
        val inspectorWidthDp: Float,
        override val overlaySidebar: OverlaySidebar,
    ) : RegularColumnPlan {
        override val toggleMode: SidebarToggleMode = SidebarToggleMode.Overlay
    }

    companion object {
        private const val HAIRLINE_DP = 1f

        fun resolve(
            layout: LodyHomeLayout.Regular,
            windowWidthDp: Float,
            panelOpen: Boolean,
            wideSidebarShown: Boolean,
            overlaySidebarOpen: Boolean,
        ): RegularColumnPlan = when (layout) {
            is LodyHomeLayout.Regular.Tall -> SingleDetail(
                detailWidthDp = max(0f, windowWidthDp),
                overlaySidebar = OverlaySidebar.Drawer(layout.drawerWidthDp, open = overlaySidebarOpen),
                toggleMode = SidebarToggleMode.Overlay,
            )
            is LodyHomeLayout.Regular.Wide -> when {
                panelOpen -> DetailAndInspector(
                    detailWidthDp = max(0f, windowWidthDp - layout.inspectorWidthDp),
                    dividerGapDp = 0f,
                    inspectorWidthDp = layout.inspectorWidthDp,
                    overlaySidebar = OverlaySidebar.Drawer(layout.sidebarWidthDp, open = overlaySidebarOpen),
                )
                wideSidebarShown -> SidebarAndDetail(
                    sidebarWidthDp = layout.sidebarWidthDp,
                    dividerGapDp = HAIRLINE_DP,
                    detailWidthDp = max(0f, windowWidthDp - layout.sidebarWidthDp - HAIRLINE_DP),
                    toggleMode = SidebarToggleMode.Inline,
                )
                else -> SingleDetail(
                    detailWidthDp = max(0f, windowWidthDp),
                    overlaySidebar = OverlaySidebar.Drawer(layout.sidebarWidthDp, open = false),
                    toggleMode = SidebarToggleMode.Inline,
                )
            }
            is LodyHomeLayout.Regular.Book -> if (panelOpen) {
                DetailAndInspector(
                    detailWidthDp = layout.leadingWidthDp,
                    dividerGapDp = layout.hingeGapDp,
                    inspectorWidthDp = layout.trailingWidthDp,
                    overlaySidebar = OverlaySidebar.BookPopover(open = overlaySidebarOpen),
                )
            } else {
                SidebarAndDetail(
                    sidebarWidthDp = layout.leadingWidthDp,
                    dividerGapDp = layout.hingeGapDp,
                    detailWidthDp = layout.trailingWidthDp,
                    toggleMode = null,
                )
            }
        }
    }
}

/**
 * Synchronous pinned-Today layout state computed directly from [RegularColumnPlan.detailWidthDp],
 * eliminating async `BoxWithConstraints -> LaunchedEffect` feedback lag.
 */
@Immutable
sealed interface PinnedTodayState {
    /** Compact, Book, open Inspector, or detail container narrower than 620 dp. */
    data object Unavailable : PinnedTodayState
    /** Pinned Today fits in the current detail container, and the user has not pinned it. */
    data object AvailableUnpinned : PinnedTodayState
    /** Pinned Today is actively mounted beside the main detail pane. */
    @Immutable
    data class Shown(
        val todayWidthDp: Float,
        val mainWidthDp: Float,
        val minWidthDp: Float,
        val maxWidthDp: Float,
    ) : PinnedTodayState
}

/**
 * Pure geometry resolver for the pinned Today column inside the secondary split container,
 * matching iOS `PinnedTodayLayout` (`Chats | Today | Main` or `Today | Main`).
 */
object PinnedTodayLayout {
    const val DEFAULT_WIDTH_DP = 360f
    const val MIN_TODAY_WIDTH_DP = 280f
    const val MAX_TODAY_WIDTH_DP = 520f
    const val MIN_MAIN_WIDTH_DP = 340f
    const val MINIMUM_CONTAINER_WIDTH_DP = MIN_TODAY_WIDTH_DP + MIN_MAIN_WIDTH_DP

    fun clampStoredWidth(widthDp: Float): Float =
        widthDp.roundToInt().toFloat().coerceIn(MIN_TODAY_WIDTH_DP, MAX_TODAY_WIDTH_DP)

    fun resolve(
        layout: LodyHomeLayout,
        detailWidthDp: Float,
        panelOpen: Boolean,
        pinned: Boolean,
        preferredWidthDp: Float,
    ): PinnedTodayState {
        val regular = layout as? LodyHomeLayout.Regular ?: return PinnedTodayState.Unavailable
        val width = max(0f, detailWidthDp)
        if (!regular.allowsPinnedToday || panelOpen || width < MINIMUM_CONTAINER_WIDTH_DP) {
            return PinnedTodayState.Unavailable
        }
        if (!pinned) return PinnedTodayState.AvailableUnpinned
        val maxAllowed = max(MIN_TODAY_WIDTH_DP, min(MAX_TODAY_WIDTH_DP, width - MIN_MAIN_WIDTH_DP))
        val clampedToday = preferredWidthDp.coerceIn(MIN_TODAY_WIDTH_DP, maxAllowed).roundToInt().toFloat()
        return PinnedTodayState.Shown(
            todayWidthDp = clampedToday,
            mainWidthDp = max(0f, width - clampedToday),
            minWidthDp = MIN_TODAY_WIDTH_DP,
            maxWidthDp = maxAllowed,
        )
    }
}

/** Device-local preferences for the pinned Today column (iOS `TodayPinnedPreferences`). */
object TodayPinnedPreferences {
    private const val PREFS_NAME = "lody-today-pinned-v1"
    private const val KEY_PINNED = "todayPinned"
    private const val KEY_WIDTH_DP = "todayPinnedColumnWidthDp"

    fun loadPinned(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_PINNED, false)

    fun storePinned(context: Context, pinned: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_PINNED, pinned).apply()
    }

    fun loadWidthDp(context: Context): Float {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getFloat(KEY_WIDTH_DP, 0f)
        return if (raw > 0f) PinnedTodayLayout.clampStoredWidth(raw) else PinnedTodayLayout.DEFAULT_WIDTH_DP
    }

    fun storeWidthDp(context: Context, widthDp: Float) {
        val clamped = PinnedTodayLayout.clampStoredWidth(widthDp)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putFloat(KEY_WIDTH_DP, clamped).apply()
    }
}

/** Combined window dimensions, active [LodyHomeLayout], and physical hinge geometry. */
@Immutable
data class LodyWindowMetrics(
    val widthDp: Float,
    val heightDp: Float,
    val hinge: HingeGeometry? = null,
) {
    val layout: LodyHomeLayout = LodyHomeLayout.resolve(widthDp, heightDp, hinge)
    val tabletop: TabletopDivision? = TabletopDivision.resolve(heightDp, hinge)
}

/** Leading header control for pages inside the regular-width detail column. */
@Immutable
data class SidebarToggleAction(
    val sidebarShown: Boolean,
    val onToggle: () -> Unit,
)

/** Pin / unpin Today column action for `TodayTopBar`; non-null means pinning is available. */
@Immutable
data class TodayPinAction(
    val isPinned: Boolean,
    val onToggle: () -> Unit,
)

/** Leading navigation control for `ChatHeader`, preventing ambiguous back + sidebar toggle states. */
@Immutable
sealed interface ChatLeadingAction {
    data object None : ChatLeadingAction
    data object Back : ChatLeadingAction
    @Immutable
    data class SidebarToggle(val action: SidebarToggleAction) : ChatLeadingAction
}

/** Destinations selectable in `InboxPadBar` (Settings is always a modal sheet, never a detail destination). */
enum class RegularDetailDestination {
    Chats,
    Today,
    Schedules;

    fun toHomeTab(): HomeTab = when (this) {
        Chats -> HomeTab.Chats
        Today -> HomeTab.Today
        Schedules -> HomeTab.Schedules
    }
}

/**
 * Type-safe presentation mode for `ChatListScreen`: either a full compact tab host (with bottom
 * tab bar and no row highlight) or a regular-width Chats sidebar (with `InboxPadBar`, selected
 * row highlight, and delegated detail/modal destinations).
 */
sealed interface HomeListHostMode {
    data class Compact(
        val activeTab: HomeTab,
        val onSelectTab: (HomeTab) -> Unit,
        val settingsPage: SettingsPage = SettingsPage.Root,
        val onSettingsPageChange: (SettingsPage) -> Unit = {},
    ) : HomeListHostMode

    data class RegularSidebar(
        val selectedSessionId: String?,
        val activeDestination: RegularDetailDestination,
        val onSelectDestination: (RegularDetailDestination) -> Unit,
        val onOpenSettings: () -> Unit,
        val onNewSchedule: () -> Unit,
    ) : HomeListHostMode
}

/** Target for opening `ScheduleEditorScreen`, replacing the magic `"+"` string sentinel. */
@Immutable
sealed interface ScheduleEditorTarget {
    data object New : ScheduleEditorTarget
    @Immutable
    data class Existing(val scheduleId: String) : ScheduleEditorTarget

    val scheduleIdOrNull: String? get() = (this as? Existing)?.scheduleId

    companion object {
        val NullableSaver: Saver<ScheduleEditorTarget?, String> = Saver(
            save = { target ->
                when (target) {
                    null -> ""
                    New -> "+"
                    is Existing -> "id:${target.scheduleId}"
                }
            },
            restore = { raw ->
                when {
                    raw.isEmpty() -> null
                    raw == "+" -> New
                    raw.startsWith("id:") -> Existing(raw.removePrefix("id:"))
                    else -> null
                }
            },
        )
    }
}

/** Single active regular-width modal sheet, preventing Create / Settings / Schedule dialogs from stacking. */
@Immutable
sealed interface RegularModal {
    data object CreateSession : RegularModal
    @Immutable
    data class Settings(val page: SettingsPage = SettingsPage.Root) : RegularModal
    @Immutable
    data class ScheduleEditor(val target: ScheduleEditorTarget) : RegularModal

    companion object {
        val NullableSaver: Saver<RegularModal?, String> = Saver(
            save = { modal ->
                when (modal) {
                    null -> ""
                    CreateSession -> "create"
                    is Settings -> "settings:${modal.page.name}"
                    is ScheduleEditor -> when (val t = modal.target) {
                        ScheduleEditorTarget.New -> "schedule:+"
                        is ScheduleEditorTarget.Existing -> "schedule:id:${t.scheduleId}"
                    }
                }
            },
            restore = { raw ->
                when {
                    raw.isEmpty() -> null
                    raw == "create" -> CreateSession
                    raw.startsWith("settings:") -> {
                        val pageName = raw.removePrefix("settings:")
                        val page = SettingsPage.entries.firstOrNull { it.name == pageName } ?: SettingsPage.Root
                        Settings(page)
                    }
                    raw == "schedule:+" -> ScheduleEditor(ScheduleEditorTarget.New)
                    raw.startsWith("schedule:id:") -> ScheduleEditor(ScheduleEditorTarget.Existing(raw.removePrefix("schedule:id:")))
                    else -> null
                }
            },
        )
    }
}

val LocalLodyWindowMetrics = compositionLocalOf {
    LodyWindowMetrics(widthDp = 411f, heightDp = 891f, hinge = null)
}

/** Observes real-time window dimensions and Jetpack WindowManager [FoldingFeature] hinge geometry. */
@Composable
fun rememberLodyWindowMetrics(activity: Activity): LodyWindowMetrics {
    val density = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    var foldingFeature by remember(activity) { mutableStateOf<FoldingFeature?>(null) }
    LaunchedEffect(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
            foldingFeature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
        }
    }
    val widthDp = with(density) { containerSize.width.toDp().value }
    val heightDp = with(density) { containerSize.height.toDp().value }
    val hinge = foldingFeature?.let { feature ->
        val bounds = feature.bounds
        HingeGeometry(
            orientation = if (feature.orientation == FoldingFeature.Orientation.VERTICAL) {
                HingeOrientation.Vertical
            } else {
                HingeOrientation.Horizontal
            },
            halfOpened = feature.state == FoldingFeature.State.HALF_OPENED,
            isSeparating = feature.isSeparating,
            boundsLeftDp = with(density) { bounds.left.toDp().value },
            boundsTopDp = with(density) { bounds.top.toDp().value },
            boundsRightDp = with(density) { bounds.right.toDp().value },
            boundsBottomDp = with(density) { bounds.bottom.toDp().value },
        )
    }
    return remember(widthDp, heightDp, hinge) {
        LodyWindowMetrics(widthDp = widthDp, heightDp = heightDp, hinge = hinge)
    }
}
