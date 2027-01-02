package app.lody.android.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.lody.android.designsystem.lodyAnimationsEnabled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Holds folded opener persistence and drawer-style expand/collapse animations for the home chat
 * list, isolating active animations from `LazyColumn` item placement animations.
 */
@Stable
internal class TreeFoldState(
    initialFolded: Set<String>,
    private val saveFolded: (Set<String>) -> Unit,
    private val scope: CoroutineScope,
    animationsEnabled: Boolean,
) {
    var folded by mutableStateOf(initialFolded)
        private set

    private val activeFolds = mutableStateMapOf<String, TreeFoldAnim>()

    // Two distinct guards disable Modifier.animateItem() (checked against Compose BOM 2026.09.00):
    // 1. While activeFolds.isNotEmpty(): suppresses item placement springs so they don't fight
    //    the drawer-style treeChildFold() height animation. (Keep permanently.)
    // 2. After activeFolds empties: suspendItemAnimations + withFrameNanos{} works around
    //    issuetracker.google.com/issues/209947592 (upstream fix "Fix lazy item animator target
    //    calculation when moving away", commit e90ebe04dd), where a row/sticky header re-entering
    //    the viewport as the list shrinks animates from the wrong origin.
    // TODO(compose): once Compose BOM includes the b/209947592 fix, remove suspendItemAnimations
    // and its withFrameNanos effect below; keep activeFolds.isNotEmpty() and toggle's cleanup.
    var suspendItemAnimations by mutableStateOf(false)
        private set

    private var animationsEnabled: Boolean = animationsEnabled

    internal fun setAnimationsEnabled(enabled: Boolean) {
        animationsEnabled = enabled
    }

    val hasActiveAnimations: Boolean
        get() = activeFolds.isNotEmpty()

    val keepingChildren: Set<String>
        get() = activeFolds.keys.toSet()

    val disableItemAnimations: Boolean
        get() = suspendItemAnimations || activeFolds.isNotEmpty()

    /** Toggles [id]'s folded state, persists it, and returns `true` when [id] is now folded. */
    fun toggle(id: String): Boolean {
        val nextFolded = if (id in folded) folded - id else folded + id
        folded = nextFolded
        saveFolded(nextFolded)
        if (!animationsEnabled) {
            activeFolds.remove(id)?.job?.cancel()
        } else {
            val targetExpanded = id !in nextFolded
            val existing = activeFolds[id]
            existing?.job?.cancel()
            val animProgress = existing?.progress ?: Animatable(if (targetExpanded) 0f else 1f)
            val anim = TreeFoldAnim(targetExpanded, animProgress)
            suspendItemAnimations = true
            activeFolds[id] = anim
            anim.job = scope.launch {
                try {
                    // Slightly crisper than LodySpring.smooth() (stiffness 246.7f) with a tight
                    // threshold so collapsing children settle cleanly before the removal frame.
                    animProgress.animateTo(
                        if (targetExpanded) 1f else 0f,
                        spring(dampingRatio = 1f, stiffness = 320f, visibilityThreshold = 0.001f),
                    )
                } finally {
                    if (activeFolds[id] === anim) activeFolds.remove(id)
                }
            }
        }
        return id in nextFolded
    }

    fun cancelAnimations() {
        activeFolds.values.forEach { it.job?.cancel() }
        activeFolds.clear()
    }

    internal fun resumeItemAnimations() {
        if (activeFolds.isEmpty()) suspendItemAnimations = false
    }

    /** Strips any currently-folded children before freezing [slots] for a drag, then cancels active animations. */
    fun prepareDrag(slots: List<ListSlot>): List<ListSlot> {
        val dragSlots = if (folded.isEmpty()) slots else slots.filterNot { it is ListSlot.Row && it.chat.nestedUnder in folded }
        cancelAnimations()
        return dragSlots
    }

    @Composable
    fun rememberChildFolds(slots: List<ListSlot>): Map<String, ChildFoldInfo> {
        val snapshot = activeFolds.toMap()
        return remember(slots, snapshot) {
            if (snapshot.isEmpty()) {
                emptyMap()
            } else {
                slots.asSequence()
                    .mapNotNull { it as? ListSlot.Row }
                    .map { it.chat }
                    .filter { it.nestedUnder in snapshot }
                    .groupBy { it.nestedUnder!! }
                    .flatMap { (parentId, list) ->
                        val anim = snapshot[parentId] ?: return@flatMap emptyList()
                        val progressState = anim.progress.asState()
                        list.mapIndexed { idx, child ->
                            child.id to ChildFoldInfo(progressState, idx, list.size, anim.targetExpanded)
                        }
                    }
                    .toMap()
            }
        }
    }
}

@Composable
internal fun rememberTreeFoldState(): TreeFoldState {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val animationsEnabled = lodyAnimationsEnabled()
    val state = remember(appContext, scope) {
        TreeFoldState(
            initialFolded = FoldedOpeners.load(appContext),
            saveFolded = { FoldedOpeners.save(appContext, it) },
            scope = scope,
            animationsEnabled = animationsEnabled,
        )
    }
    SideEffect {
        state.setAnimationsEnabled(animationsEnabled)
    }
    DisposableEffect(state) {
        onDispose { state.cancelAnimations() }
    }
    LaunchedEffect(state, animationsEnabled) {
        if (!animationsEnabled) state.cancelAnimations()
    }
    // Re-enable animateItem() one frame after the last child is removed, so the removal
    // itself doesn't animate and the animator's wrong-origin branch is never hit.
    LaunchedEffect(state, state.hasActiveAnimations, state.suspendItemAnimations) {
        if (!state.hasActiveAnimations && state.suspendItemAnimations) {
            withFrameNanos {}
            state.resumeItemAnimations()
        }
    }
    return state
}

/** An active drawer-style fold/expand animation for one opener's nested children. */
private class TreeFoldAnim(
    val targetExpanded: Boolean,
    val progress: Animatable<Float, AnimationVector1D>,
    var job: Job? = null,
)

@Stable
internal data class ChildFoldInfo(
    val progress: State<Float>,
    val index: Int,
    val total: Int,
    val expanding: Boolean,
) {
    val isCollapsing: Boolean
        get() = !expanding
}

/** Drawer-style height animation sliding a folded opener's children up under the summary
 *  bar. This is the intended collapse/expand UX and stays even after the workaround above
 *  is removed. */
internal fun Modifier.treeChildFold(info: ChildFoldInfo?): Modifier {
    if (info == null) return this
    return this
        .then(if (info.isCollapsing) Modifier.clearAndSetSemantics {} else Modifier)
        .clipToBounds()
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val total = info.total.coerceAtLeast(1)
            val collapsedCount = (1f - info.progress.value.coerceIn(0f, 1f)) * total
            val childFraction = (info.index + 1 - collapsedCount).coerceIn(0f, 1f)
            val height = (placeable.height * childFraction).roundToInt()
            if (height <= 0) {
                layout(placeable.width, 0) {}
            } else {
                layout(placeable.width, height) {
                    placeable.placeRelativeWithLayer(0, height - placeable.height) {
                        alpha = (childFraction / 0.7f).coerceIn(0f, 1f)
                    }
                }
            }
        }
}
