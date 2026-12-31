package app.lody.android.firstrun

import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyAnimationsEnabled
import kotlin.math.IEEErem
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** [stay] is how long autoplay rests on the page; [duration] is its picture's loop, both in seconds. */
private class FirstRunPage(
    val stay: Float, val duration: Float, @param:StringRes val title: Int, @param:StringRes val body: Int,
    val picture: @Composable (FloatState) -> Unit,
)

private val pages = listOf(
    FirstRunPage(6.25f, CONNECT_ART_SECONDS, R.string.first_run_connect_title, R.string.first_run_connect_body) { FirstRunConnectArt(it) },
    FirstRunPage(7.5f, PARALLEL_ART_SECONDS, R.string.first_run_parallel_title, R.string.first_run_parallel_body) { FirstRunParallelArt(it) },
    FirstRunPage(8.15f, BUILD_ART_SECONDS, R.string.first_run_build_title, R.string.first_run_build_body) { FirstRunBuildArt(it) },
)

/** Picture, heading, text: all leave at once, and each takes a little longer to settle. */
private val settleStiffness = listOf(221f, 164f, 126f)

private val TextWidth = 264.dp
private val TextRoom = 96.dp
private val DotSize = 7.dp

/**
 * What Lody does, in three pages that loop. Every page stays composed and its picture holds still
 * while pages move, so a page change only shifts and fades finished layers. Autoplay ends with the
 * first swipe or dot, and never runs with animations off or TalkBack exploring.
 */
@Composable
internal fun FirstRunCarousel(playing: Boolean, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    val animates = remember { lodyAnimationsEnabled() }
    val tasks = rememberCoroutineScope()
    // Page positions without an end: page 3 is page 0 again. One per part, read only by layers.
    var target by rememberSaveable { mutableIntStateOf(0) }
    val positions = remember { settleStiffness.map { Animatable(target.toFloat()) } }
    var automatic by rememberSaveable { mutableStateOf(true) }
    var moving by remember { mutableStateOf(false) }
    val runs = remember { mutableStateListOf(*Array(pages.size) { 0 }) }
    var slide by remember { mutableStateOf<Job?>(null) }
    var width by remember { mutableIntStateOf(1) }
    val page = target.mod(pages.size)

    fun offset(index: Int, part: Int) = (index - positions[part].value).IEEErem(pages.size.toFloat())

    /** [speed] is the finger's, in pages per second towards the following page. */
    fun slideBy(step: Int, speed: Float = 0f) {
        slide?.cancel()
        target += step
        moving = true
        slide = tasks.launch {
            positions.mapIndexed { part, position ->
                val left = target - position.value
                val velocity = if (speed * left > 0) speed.coerceIn(-12 * abs(left), 12 * abs(left)) else 0f
                launch {
                    if (animates) position.animateTo(target.toFloat(), spring(1f, settleStiffness[part], 0.001f), velocity)
                    else position.snapTo(target.toFloat())
                }
            }.joinAll()
            for (index in runs.indices) if (index != target.mod(pages.size)) runs[index]++
            moving = false
        }
    }

    /** A page change someone asked for, which autoplay is not. */
    fun turn(step: Int, speed: Float = 0f) {
        if (step != 0) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        slideBy(step, speed)
    }

    LaunchedEffect(playing, moving, automatic, target) {
        if (!playing || moving || !automatic || !animates) return@LaunchedEffect
        delay((pages[page].stay * 1000).toLong())
        if (accessibility?.isTouchExplorationEnabled != true) slideBy(1)
    }

    val drag = rememberDraggableState { delta ->
        val next = (positions[0].value - delta / width).coerceIn(target - 1f, target + 1f)
        tasks.launch { positions.forEach { it.snapTo(next) } }
    }
    Column(modifier.fillMaxWidth().clipToBounds(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.weight(1f).fillMaxWidth().onSizeChanged { width = it.width.coerceAtLeast(1) }.draggable(
                drag, Orientation.Horizontal,
                onDragStarted = {
                    automatic = false
                    moving = true
                    slide?.cancel()
                    // Take over from a slide stopped part of the way.
                    positions.forEach { it.snapTo(positions[0].value) }
                },
                onDragStopped = { velocity ->
                    val speed = -velocity / width
                    val past = positions[0].value - target
                    turn((past + 0.2f * speed).roundToInt().coerceIn(-1, 1), speed)
                },
            ),
        ) {
            pages.forEachIndexed { index, content ->
                fun part(which: Int) = Modifier.fillMaxWidth().graphicsLayer {
                    val away = offset(index, which)
                    alpha = (1 - abs(away)).coerceAtLeast(0f)
                    translationX = if (animates) away * size.width else 0f
                }
                val time = rememberFirstRunTime(content.duration, playing && !moving && index == page, runs[index])
                Column(Modifier.fillMaxSize().then(if (index == page) Modifier else Modifier.clearAndSetSemantics {})) {
                    Box(part(0).weight(1f)) { content.picture(time) }
                    Column(Modifier.heightIn(min = TextRoom)) {
                        Text(
                            stringResource(content.title),
                            part(1).padding(horizontal = LodySpacing.lg).semantics { heading() },
                            style = LodyTheme.typography.largeTitle.copy(lineBreak = LineBreak.Heading),
                            color = colors.textPrimary, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(LodySpacing.md))
                        Box(part(2), contentAlignment = Alignment.TopCenter) {
                            Text(
                                stringResource(content.body), Modifier.widthIn(max = TextWidth),
                                style = LodyTheme.typography.body.copy(lineBreak = LineBreak.Heading),
                                color = colors.textSecondary, textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
        Row(Modifier.height(LodySize.touchTarget), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            pages.forEachIndexed { index, content ->
                val label = stringResource(content.title)
                Box(
                    Modifier.size(LodySize.controlXs, LodySize.touchTarget)
                        .clickable(interactionSource = null, indication = null, role = Role.Tab) {
                            automatic = false
                            turn((index - page).toFloat().IEEErem(pages.size.toFloat()).roundToInt())
                        }
                        .semantics { contentDescription = label; selected = index == page },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(DotSize).background(if (index == page) colors.textPrimary else colors.borderStrong, CircleShape)) }
            }
        }
    }
}
