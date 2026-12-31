package app.lody.android.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val RAIL_LINGER_MS = 1_800L
private const val SCRUB_HOLD_MS = 160L
private val RAIL_MIN_HEIGHT = 48.dp
private val PREVIEW_CARD_GAP = 10.dp
private val PREVIEW_CARD_MIN_WIDTH = 180.dp
private val PREVIEW_CARD_MAX_WIDTH = 256.dp

/**
 * Isolated overlay hosting the backgroundless right-edge outline tick rail (aligned with Lody
 * Desktop's `ConversationOutlineRail`), the desktop-style Popover preview card beside the active
 * tick while scrubbing, and the full-round bottom sheet on tap.
 */
@Composable
internal fun ScopedConversationOutlineOverlay(
    controller: ConversationOutlineController,
    listState: LazyListState,
    enabled: Boolean,
    topInset: Dp,
    bottomInsetProvider: () -> Dp,
    overlayCrowdedProvider: () -> Boolean,
    historyHasMore: Boolean,
    historyLoading: Boolean,
    onLoadEarlier: () -> Unit,
    modifier: Modifier = Modifier,
    tabletop: app.lody.android.home.TabletopDivision? = null,
) {
    val entries = controller.entries
    val activeIndex = controller.activeIndex
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val windowMetrics = app.lody.android.home.LocalLodyWindowMetrics.current
    val inInspectorHost = app.lody.android.home.LocalLodyInspector.current != null
    val isRegularLayout = windowMetrics.layout.isRegular
    var foreground by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var visibility by remember(controller) { mutableStateOf(ConversationOutlineVisibility()) }
    var scrubIndex by remember(controller) { mutableStateOf<Int?>(null) }
    var scrubTouchYInRailPx by remember(controller) { mutableFloatStateOf(0f) }
    val defaultCardHeightPx = with(LocalDensity.current) { 112.dp.roundToPx() }
    var previewCardHeightPx by remember { mutableIntStateOf(defaultCardHeightPx) }
    var persistentRail by remember(controller) { mutableStateOf(false) }

    DisposableEffect(lifecycle, controller) {
        val observer = LifecycleEventObserver { _, _ ->
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!foreground) {
                visibility = ConversationOutlineVisibility()
                scrubIndex = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val crowded = overlayCrowdedProvider()
    val scrollable = listState.canScrollForward || listState.canScrollBackward
    // Hide the bare right rail while the full outline directory is docked in the adjacent Inspector.
    val hiddenByDockedInspector = inInspectorHost && controller.sheetOpen
    val available = enabled && foreground && !crowded && !hiddenByDockedInspector && controller.available && scrollable
    val scrolling = listState.isScrollInProgress

    val lingerMillis = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = RAIL_LINGER_MS,
        containsIcons = true,
        containsControls = true,
    ) ?: RAIL_LINGER_MS

    LaunchedEffect(available, scrolling, persistentRail) {
        visibility = visibility.update(available = available, scrolling = scrolling, persistent = persistentRail)
        if (!available) scrubIndex = null
    }
    LaunchedEffect(visibility, available, lingerMillis) {
        if (available && visibility.lingering) {
            delay(lingerMillis)
            visibility = visibility.hide()
        }
    }

    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val latestEntries by rememberUpdatedState(entries)
    val railLabel = stringResource(R.string.chat_outline_rail_label)
    // Preserve tabletop invariant: read `WindowInsets.ime` ONLY when `tabletop != null`.
    val activeTabletop = if (tabletop != null && enabled) {
        val imeOpen = WindowInsets.ime.getBottom(density) > 0
        tabletop.takeUnless { imeOpen }
    } else {
        null
    }

    if (available || visibility.shown) {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val shouldPersist = ConversationOutlineGeometry.shouldKeepRailPersistent(maxWidth.value, isRegularLayout)
            LaunchedEffect(shouldPersist) { persistentRail = shouldPersist }

            val bottomInset = bottomInsetProvider()
            val topPx = with(density) { (topInset + LodySpacing.sm).toPx() }
            val fullHeightPx = with(density) { maxHeight.toPx() }
            val totalHeightPx = if (activeTabletop != null) {
                minOf(fullHeightPx, with(density) { activeTabletop.topHeightDp.dp.toPx() })
            } else fullHeightPx
            val bottomReservePx = with(density) {
                if (activeTabletop != null) LodySpacing.md.toPx() else (bottomInset + LodySpacing.sm).toPx()
            }
            val totalWidthPx = with(density) { maxWidth.toPx() }
            val safeHeightPx = (totalHeightPx - topPx - bottomReservePx).coerceAtLeast(0f)

            val pitchPx = with(density) { ConversationOutlineGeometry.TICK_PITCH_DP.dp.toPx() }
            val vPadPx = with(density) { ConversationOutlineGeometry.RAIL_VERTICAL_PADDING_DP.dp.toPx() }
            val maxRailHeightPx = minOf(
                safeHeightPx * ConversationOutlineGeometry.RAIL_MAX_HEIGHT_RATIO,
                with(density) { ConversationOutlineGeometry.RAIL_MAX_HEIGHT_DP.dp.toPx() },
            )
            val maxTicks = ((maxRailHeightPx - vPadPx * 2f) / pitchPx).toInt().coerceAtLeast(4)
            val landmarks = remember(entries.size, maxTicks) { ConversationOutlineGeometry.landmarks(entries.size, maxTicks) }
            val minRailPx = with(density) { RAIL_MIN_HEIGHT.toPx() }
            val railHeightPx = (landmarks.size * pitchPx + vPadPx * 2f).coerceIn(
                minRailPx.coerceAtMost(safeHeightPx.coerceAtLeast(minRailPx)),
                maxRailHeightPx.coerceAtLeast(minRailPx),
            )
            val railWidthDp = ConversationOutlineGeometry.RAIL_HIT_WIDTH_DP.dp
            val railWidthPx = with(density) { railWidthDp.toPx() }
            val railTopPx = (topPx + (safeHeightPx - railHeightPx) / 2f)
                .coerceIn(topPx, (totalHeightPx - bottomReservePx - railHeightPx).coerceAtLeast(topPx))
            val railLeftPx = (totalWidthPx - railWidthPx).coerceAtLeast(0f)

            val displayIndex = (scrubIndex ?: activeIndex).coerceIn(0, (entries.size - 1).coerceAtLeast(0))
            val currentTitle = entries.getOrNull(displayIndex)?.let { roundDisplayTitle(it) }.orEmpty()
            val previewEntry = scrubIndex?.let { entries.getOrNull(it) }

            if (available && safeHeightPx >= minRailPx) {
                // Backgroundless floating tick rail aligned with Lody Desktop.
                AnimatedVisibility(
                    visible = visibility.shown,
                    modifier = Modifier
                        .offset { IntOffset(railLeftPx.roundToInt(), railTopPx.roundToInt()) }
                        .then(if (visibility.shown) Modifier else Modifier.clearAndSetSemantics {}),
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(200)),
                ) {
                    OutlineTickRail(
                        entries = entries,
                        landmarks = landmarks,
                        activeIndex = displayIndex,
                        scrubIndex = scrubIndex,
                        railWidth = railWidthDp,
                        railHeight = with(density) { railHeightPx.toDp() },
                        railLabel = railLabel,
                        currentStateDescription = stringResource(
                            R.string.chat_outline_round_position,
                            displayIndex + 1,
                            entries.size,
                            currentTitle,
                        ),
                        touchEnabled = visibility.shown,
                        onOpenSheet = {
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            controller.openSheet()
                        },
                        onSelectProgress = { target ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.requestJumpAt(target)
                        },
                        onGestureModifier = Modifier.pointerInput(entries.size, railHeightPx, vPadPx) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                if (down.position.x !in 0f..size.width.toFloat() ||
                                    down.position.y !in 0f..size.height.toFloat()
                                ) {
                                    return@awaitEachGesture
                                }
                                down.consume()
                                visibility = visibility.update(available = true, touching = true)
                                var scrubbing = false
                                var currentScrub = ConversationOutlineGeometry.scrubRoundIndex(
                                    yPx = down.position.y,
                                    verticalPaddingPx = vPadPx,
                                    railHeightPx = railHeightPx,
                                    totalCount = latestEntries.size,
                                )
                                var latestY = down.position.y
                                val holdJob: Job = scope.launch {
                                    delay(SCRUB_HOLD_MS)
                                    if (!scrubbing) {
                                        scrubbing = true
                                        scrubTouchYInRailPx = latestY
                                        scrubIndex = currentScrub
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                                var releasedNormally = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            change.consume()
                                            releasedNormally = true
                                            break
                                        }
                                        latestY = change.position.y
                                        val moved = (change.position - down.position).getDistance()
                                        if (!scrubbing && moved >= viewConfiguration.touchSlop) {
                                            holdJob.cancel()
                                            scrubbing = true
                                            currentScrub = ConversationOutlineGeometry.scrubRoundIndex(
                                                yPx = latestY,
                                                verticalPaddingPx = vPadPx,
                                                railHeightPx = railHeightPx,
                                                totalCount = latestEntries.size,
                                            )
                                            scrubTouchYInRailPx = latestY
                                            scrubIndex = currentScrub
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        } else if (scrubbing) {
                                            scrubTouchYInRailPx = latestY
                                            val next = ConversationOutlineGeometry.scrubRoundIndex(
                                                yPx = latestY,
                                                verticalPaddingPx = vPadPx,
                                                railHeightPx = railHeightPx,
                                                totalCount = latestEntries.size,
                                            )
                                            if (next != currentScrub) {
                                                currentScrub = next
                                                scrubIndex = next
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        }
                                        change.consume()
                                    }
                                } finally {
                                    holdJob.cancel()
                                    val finalScrub = if (scrubbing) currentScrub else null
                                    scrubIndex = null
                                    visibility = visibility.update(
                                        available = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                                        touching = false,
                                    )
                                    if (releasedNormally) {
                                        if (finalScrub != null) {
                                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                            controller.requestJumpAt(finalScrub)
                                        } else {
                                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                            controller.openSheet()
                                        }
                                    }
                                }
                            }
                        },
                    )
                }

                val visualTrackReserveDp = ConversationOutlineGeometry.RAIL_EDGE_INSET_DP.dp +
                    ConversationOutlineGeometry.BELL_PEAK_WIDTH_DP.dp + PREVIEW_CARD_GAP
                val visualReservePx = with(density) { visualTrackReserveDp.toPx() }
                val cardMaxWidthDp = minOf(
                    PREVIEW_CARD_MAX_WIDTH,
                    with(density) { (totalWidthPx - visualReservePx - LodySpacing.lg.toPx()).coerceAtLeast(PREVIEW_CARD_MIN_WIDTH.toPx()).toDp() },
                )
                val targetCenterYPx = railTopPx + scrubTouchYInRailPx.coerceIn(0f, railHeightPx)
                val minCardTopPx = topPx
                val maxCardTopPx = (totalHeightPx - bottomReservePx - previewCardHeightPx).coerceAtLeast(minCardTopPx)
                val cardTopPx = (targetCenterYPx - previewCardHeightPx / 2f).coerceIn(minCardTopPx, maxCardTopPx)

                AnimatedVisibility(
                    visible = previewEntry != null,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = visualTrackReserveDp)
                        .offset { IntOffset(0, cardTopPx.roundToInt()) },
                    enter = fadeIn(tween(110)) + scaleIn(tween(130), initialScale = 0.96f),
                    exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.96f),
                ) {
                    previewEntry?.let { entry ->
                        OutlinePreviewCard(
                            entry = entry,
                            totalRounds = entries.size,
                            modifier = Modifier
                                .widthIn(min = PREVIEW_CARD_MIN_WIDTH, max = cardMaxWidthDp)
                                .onSizeChanged { previewCardHeightPx = it.height },
                        )
                    }
                }
            }
        }
    }

    if (controller.sheetOpen && controller.available) {
        ConversationOutlineSheet(
            entries = entries,
            activeIndex = activeIndex,
            historyHasMore = historyHasMore,
            historyLoading = historyLoading,
            onLoadEarlier = onLoadEarlier,
            onSelect = { entry ->
                // In Wide/Book side-by-side Inspector keep the outline open for rapid comparison;
                // on Compact modal sheet dismiss immediately on jump.
                if (!inInspectorHost) controller.closeSheet()
                controller.requestJump(entry)
            },
            onDismiss = { controller.closeSheet() },
        )
    }
}

/** Bare floating tick rail with no background capsule or border, matching Lody Desktop. */
@Composable
private fun OutlineTickRail(
    entries: List<ConversationOutlineEntry>,
    landmarks: List<Int>,
    activeIndex: Int,
    scrubIndex: Int?,
    railWidth: Dp,
    railHeight: Dp,
    railLabel: String,
    currentStateDescription: String,
    touchEnabled: Boolean,
    onOpenSheet: () -> Unit,
    onSelectProgress: (Int) -> Unit,
    onGestureModifier: Modifier,
) {
    val colors = LodyTheme.colors
    val scrubbing = scrubIndex != null
    val targetFraction = ConversationOutlineGeometry.normalizedPosition(activeIndex, entries.size)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = if (scrubbing) {
            spring(stiffness = Spring.StiffnessHigh, dampingRatio = Spring.DampingRatioNoBouncy)
        } else {
            spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)
        },
        label = "outline-active-fraction",
    )
    val scrubSlot = if (scrubIndex != null && landmarks.size > 1 && entries.size > 1) {
        ConversationOutlineGeometry.normalizedPosition(scrubIndex, entries.size) * (landmarks.size - 1).toFloat()
    } else if (scrubIndex != null) {
        0f
    } else {
        -1f
    }
    val openLabel = stringResource(R.string.chat_outline_open_directory)

    Box(
        modifier = Modifier
            .size(railWidth, railHeight)
            .semantics {
                contentDescription = railLabel
                stateDescription = currentStateDescription
                role = Role.Button
                if (entries.size >= 2) {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = activeIndex.coerceIn(0, entries.lastIndex).toFloat(),
                        range = 0f..entries.lastIndex.toFloat(),
                        steps = (entries.size - 2).coerceAtLeast(0),
                    )
                    setProgress { value ->
                        if (!value.isFinite()) false
                        else {
                            onSelectProgress(value.roundToInt().coerceIn(entries.indices))
                            true
                        }
                    }
                }
                onClick(label = openLabel) {
                    onOpenSheet()
                    true
                }
            }
            .then(if (touchEnabled) onGestureModifier else Modifier),
    ) {
        // Desktop tokens: resting muted-foreground 32% (50% while hovering/scrubbing),
        // active bar foreground 80%.
        val tickInk = if (scrubbing) colors.textTertiary.copy(alpha = 0.55f) else colors.textTertiary.copy(alpha = 0.36f)
        val activeInk = if (scrubbing) colors.accentDefault else colors.textPrimary.copy(alpha = 0.85f)
        Canvas(Modifier.fillMaxSize()) {
            if (landmarks.isEmpty()) return@Canvas
            val vPad = ConversationOutlineGeometry.RAIL_VERTICAL_PADDING_DP.dp.toPx()
            val edgeInset = ConversationOutlineGeometry.RAIL_EDGE_INSET_DP.dp.toPx()
            val lineHeight = ConversationOutlineGeometry.TICK_LINE_HEIGHT_DP.dp.toPx()
            val radius = CornerRadius(lineHeight / 2f, lineHeight / 2f)
            val usableHeight = (size.height - vPad * 2f).coerceAtLeast(lineHeight)
            val slotStep = if (landmarks.size > 1) (usableHeight - lineHeight) / (landmarks.size - 1).toFloat() else 0f
            val rightEdge = size.width - edgeInset
            val maxTrackWidth = (size.width - edgeInset).coerceAtLeast(lineHeight)

            for (slot in landmarks.indices) {
                val entry = entries.getOrNull(landmarks[slot]) ?: continue
                val resting = ConversationOutlineGeometry.restingWidthDp(entry.weight)
                val widthDp = if (scrubSlot >= 0f) {
                    ConversationOutlineGeometry.tickWidthDp(resting, slot - scrubSlot)
                } else {
                    resting
                }
                val widthPx = widthDp.dp.toPx().coerceAtMost(maxTrackWidth)
                val top = vPad + slot * slotStep
                drawRoundRect(
                    color = tickInk,
                    topLeft = Offset(rightEdge - widthPx, top),
                    size = Size(widthPx, lineHeight),
                    cornerRadius = radius,
                )
            }

            // Single arithmetic active bar gliding over the bare right-aligned ticks.
            val activeWidthDp = if (scrubbing) {
                ConversationOutlineGeometry.BELL_PEAK_WIDTH_DP
            } else {
                ConversationOutlineGeometry.ACTIVE_TICK_WIDTH_DP
            }
            val activeWidthPx = activeWidthDp.dp.toPx().coerceAtMost(maxTrackWidth)
            val activeTop = vPad + animatedFraction * (usableHeight - lineHeight)
            drawRoundRect(
                color = activeInk,
                topLeft = Offset(rightEdge - activeWidthPx, activeTop),
                size = Size(activeWidthPx, lineHeight),
                cornerRadius = radius,
            )
        }
    }
}
