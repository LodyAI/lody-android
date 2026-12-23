package app.lody.android.today

import app.lody.android.designsystem.LodyInlinePillStyles
import app.lody.android.designsystem.drawInlineTextPills
import app.lody.android.designsystem.withInlinePill
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CatalogSnapshot
import kotlinx.coroutines.delay

/** Static 12 dp status icon matching specs/today-outline.md and iOS TodayRowRenderer. */
@Composable
fun TodaySessionStatusIcon(
    status: TodaySessionStatus,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    when (status) {
        TodaySessionStatus.Waiting -> Icon(
            LodyIcons.Hand,
            contentDescription = null,
            tint = colors.accent,
            modifier = modifier.size(size),
        )
        is TodaySessionStatus.Later -> Icon(
            LodyIcons.Clock,
            contentDescription = null,
            tint = colors.accent,
            modifier = modifier.size(size),
        )
        TodaySessionStatus.SettledOrArchived -> Icon(
            LodyIcons.StateDone,
            contentDescription = null,
            tint = colors.tertiaryLabel,
            modifier = modifier.size(size),
        )
        TodaySessionStatus.Running -> Canvas(modifier.size(size)) {
            val stroke = 1.25.dp.toPx()
            val inset = stroke / 2f + 0.5.dp.toPx()
            val diameter = this.size.minDimension - inset * 2f
            val topLeft = Offset(inset, inset)
            drawOval(
                color = colors.accent,
                topLeft = topLeft,
                size = Size(diameter, diameter),
                style = Stroke(width = stroke),
            )
            drawArc(
                color = colors.accent,
                startAngle = -90f,
                sweepAngle = 180f,
                useCenter = true,
                topLeft = topLeft,
                size = Size(diameter, diameter),
            )
        }
        TodaySessionStatus.Unread -> Canvas(modifier.size(size)) {
            val stroke = 1.25.dp.toPx()
            val inset = stroke / 2f + 0.5.dp.toPx()
            val diameter = this.size.minDimension - inset * 2f
            drawOval(
                color = colors.accent,
                topLeft = Offset(inset, inset),
                size = Size(diameter, diameter),
                style = Stroke(width = stroke),
            )
            drawCircle(
                color = colors.accent,
                radius = diameter * 0.24f,
                center = center,
            )
        }
        TodaySessionStatus.Idle -> Canvas(modifier.size(size)) {
            val stroke = 1.25.dp.toPx()
            val inset = stroke / 2f + 0.5.dp.toPx()
            val diameter = this.size.minDimension - inset * 2f
            drawOval(
                color = colors.accent,
                topLeft = Offset(inset, inset),
                size = Size(diameter, diameter),
                style = Stroke(
                    width = stroke,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.4.dp.toPx(), 2.0.dp.toPx()), 0f),
                ),
            )
        }
        TodaySessionStatus.Missing -> Canvas(modifier.size(size)) {
            val stroke = 1.25.dp.toPx()
            val inset = stroke / 2f + 0.5.dp.toPx()
            val diameter = this.size.minDimension - inset * 2f
            drawOval(
                color = colors.tertiaryLabel,
                topLeft = Offset(inset, inset),
                size = Size(diameter, diameter),
                style = Stroke(width = stroke),
            )
            drawLine(
                color = colors.tertiaryLabel,
                start = Offset(inset + diameter * 0.2f, inset + diameter * 0.2f),
                end = Offset(inset + diameter * 0.8f, inset + diameter * 0.8f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

private data class RenderedDisplaySpan(
    val modelOffset: Int,
    val displayStart: Int,
    val displayEnd: Int,
    val kind: String,
    val id: String,
)

/**
 * Browse-mode rich text with naturally flowing inline mentions (status icon + optional countdown or
 * member initial dot joined via U+2060 WORD JOINER to the wrapping title).
 */
@Composable
fun TodayBrowseRichText(
    text: String,
    mentions: List<TodayMentionRef>,
    isDone: Boolean,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    colors: TodayColors,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    onTapProse: (modelOffset: Int) -> Unit,
    onTapSessionMention: (sessionId: String) -> Unit,
    onTapMemberMention: (userId: String) -> Unit,
    onLongPress: (() -> Unit)? = null,
) {
    val missingTitle = stringResource(R.string.today_mention_session_missing)
    val unknownMember = stringResource(R.string.today_mention_unknown_member)
    val unsupportedTitle = stringResource(R.string.today_mention_unsupported)
    val baseColor = if (isDone) colors.tertiaryLabel else colors.label
    val baseDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None

    val inlineContent = remember(text, mentions, snapshot, members, colors, textStyle.fontSize) {
        LinkedHashMap<String, InlineTextContent>()
    }
    val displaySpans = remember { ArrayList<RenderedDisplaySpan>() }
    val modelOffsetByDisplayIndex = remember { ArrayList<Int>() }

    val annotated = remember(text, mentions, isDone, snapshot, members, colors, missingTitle, unknownMember, unsupportedTitle) {
        inlineContent.clear()
        displaySpans.clear()
        modelOffsetByDisplayIndex.clear()
        val mentionsByStart = mentions.associateBy { it.start }
        buildAnnotatedString {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch == TodayRichTextCodec.MENTION_CHAR) {
                    val mention = mentionsByStart[i]
                    val start = length
                    when (mention?.kind) {
                        "session" -> {
                            val resolved = TodaySessionStatusResolver.resolve(mention.id, snapshot, missingTitle)
                            val key = "session_$i"
                            val countdown = (resolved.status as? TodaySessionStatus.Later)?.countdown
                            val widthSp = if (countdown != null) (18 + countdown.length * 7).sp else 17.sp
                            inlineContent[key] = InlineTextContent(
                                Placeholder(widthSp, 16.sp, PlaceholderVerticalAlign.TextCenter),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TodaySessionStatusIcon(resolved.status, colors, size = 13.dp)
                                    if (countdown != null) {
                                        Spacer(Modifier.width(2.dp))
                                        Text(
                                            countdown,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.accent,
                                            maxLines = 1,
                                        )
                                    }
                                    Spacer(Modifier.width(3.dp))
                                }
                            }
                            val titleColor = when (resolved.status) {
                                TodaySessionStatus.SettledOrArchived, TodaySessionStatus.Missing -> colors.tertiaryLabel
                                else -> colors.accent
                            }
                            val fill = when (resolved.status) {
                                TodaySessionStatus.SettledOrArchived, TodaySessionStatus.Missing -> colors.mentionDoneFill
                                else -> colors.mentionFill
                            }
                            val deco = if (resolved.status == TodaySessionStatus.SettledOrArchived) TextDecoration.LineThrough else TextDecoration.None
                            withInlinePill(
                                spanStyle = SpanStyle(color = titleColor, textDecoration = deco),
                                pillStyle = LodyInlinePillStyles.reference(fill = fill),
                            ) {
                                appendInlineContent(key, "\uFFFC")
                                append(TodayRichTextCodec.WORD_JOINER)
                                append(resolved.title)
                            }
                            val end = length
                            displaySpans.add(RenderedDisplaySpan(i, start, end, "session", mention.id))
                            repeat(end - start) { modelOffsetByDisplayIndex.add(i) }
                        }
                        "member" -> {
                            val name = members[mention.id]?.name?.ifBlank { null } ?: unknownMember
                            val key = "member_$i"
                            inlineContent[key] = InlineTextContent(
                                Placeholder(18.sp, 16.sp, PlaceholderVerticalAlign.TextCenter),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.size(14.dp).background(colors.memberAvatarFill, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            name.trim().take(1).uppercase(),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.accent,
                                        )
                                    }
                                    Spacer(Modifier.width(3.dp))
                                }
                            }
                            withInlinePill(
                                spanStyle = SpanStyle(color = colors.accent),
                                pillStyle = LodyInlinePillStyles.reference(fill = colors.mentionFill),
                            ) {
                                appendInlineContent(key, "\uFFFC")
                                append(TodayRichTextCodec.WORD_JOINER)
                                append("@")
                                append(name)
                            }
                            val end = length
                            displaySpans.add(RenderedDisplaySpan(i, start, end, "member", mention.id))
                            repeat(end - start) { modelOffsetByDisplayIndex.add(i) }
                        }
                        else -> {
                            withInlinePill(
                                spanStyle = SpanStyle(color = colors.secondaryLabel),
                                pillStyle = LodyInlinePillStyles.reference(fill = colors.mentionDoneFill),
                            ) {
                                append(unsupportedTitle)
                            }
                            val end = length
                            displaySpans.add(RenderedDisplaySpan(i, start, end, mention?.kind.orEmpty(), mention?.id.orEmpty()))
                            repeat(end - start) { modelOffsetByDisplayIndex.add(i) }
                        }
                    }
                } else {
                    withStyle(SpanStyle(color = baseColor, textDecoration = baseDecoration)) {
                        append(ch)
                    }
                    modelOffsetByDisplayIndex.add(i)
                }
                i += 1
            }
        }
    }

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    Text(
        text = annotated,
        inlineContent = inlineContent,
        style = textStyle.copy(color = baseColor),
        onTextLayout = { layoutResult = it },
        modifier = modifier
            .drawInlineTextPills { layoutResult }
            .pointerInput(annotated, displaySpans.size, onLongPress) {
            detectTapGestures(
                onTap = { pos ->
                    val layout = layoutResult
                    if (layout == null || annotated.isEmpty()) {
                        onTapProse(text.length)
                        return@detectTapGestures
                    }
                    val displayIndex = layout.getOffsetForPosition(pos).coerceIn(0, annotated.length)
                    val hitSpan = displaySpans.firstOrNull { displayIndex in it.displayStart until it.displayEnd }
                    if (hitSpan != null) {
                        when (hitSpan.kind) {
                            "session" -> onTapSessionMention(hitSpan.id)
                            "member" -> onTapMemberMention(hitSpan.id)
                            else -> onTapProse(hitSpan.modelOffset + 1)
                        }
                        return@detectTapGestures
                    }
                    val modelOffset = if (displayIndex >= modelOffsetByDisplayIndex.size) {
                        text.length
                    } else {
                        modelOffsetByDisplayIndex[displayIndex]
                    }
                    onTapProse(modelOffset)
                },
                onLongPress = onLongPress?.let { handler -> { handler() } },
            )
        },
    )
}

/**
 * Transforms model text (1 char U+FFFC per mention) into human-readable inline mention tokens
 * while preserving exact bidirectional caret mapping so mentions remain atomic entities in edit mode.
 */
internal class TodayEditorVisualTransformation(
    private val mentions: List<TodayMentionRef>,
    private val selectedMentionOffset: Int?,
    private val resolveLabel: (TodayMentionRef) -> Pair<String, Boolean>,
    private val colors: TodayColors,
    private val isDone: Boolean,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (mentions.isEmpty() || TodayRichTextCodec.MENTION_CHAR !in raw) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        val byStart = mentions.associateBy { it.start }
        val originalToTransformed = IntArray(raw.length + 1)
        val transformedToOriginalList = ArrayList<Int>(raw.length + 32)
        val out = buildAnnotatedString {
            for (i in raw.indices) {
                originalToTransformed[i] = length
                val ch = raw[i]
                if (ch == TodayRichTextCodec.MENTION_CHAR) {
                    val mention = byStart[i]
                    val (label, muted) = if (mention != null) resolveLabel(mention) else ("?" to true)
                    val selected = selectedMentionOffset == i
                    val bg = when {
                        selected -> colors.mentionSelectedFill
                        muted -> colors.mentionDoneFill
                        else -> colors.mentionFill
                    }
                    val fg = if (muted) colors.tertiaryLabel else colors.accent
                    val token = label
                    withInlinePill(
                        spanStyle = SpanStyle(
                            color = fg,
                            textDecoration = if (muted && mention?.kind == "session") TextDecoration.LineThrough else TextDecoration.None,
                        ),
                        pillStyle = LodyInlinePillStyles.reference(fill = bg),
                    ) {
                        append(token)
                    }
                    // Map interior display positions back to the mention boundary.
                    for (k in token.indices) {
                        transformedToOriginalList.add(if (k < token.length / 2) i else i + 1)
                    }
                } else {
                    if (isDone) {
                        withStyle(SpanStyle(color = colors.tertiaryLabel, textDecoration = TextDecoration.LineThrough)) {
                            append(ch)
                        }
                    } else {
                        append(ch)
                    }
                    transformedToOriginalList.add(i)
                }
            }
            originalToTransformed[raw.length] = length
            transformedToOriginalList.add(raw.length)
        }
        val transformedLen = out.length
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                originalToTransformed[offset.coerceIn(0, raw.length)]

            override fun transformedToOriginal(offset: Int): Int =
                transformedToOriginalList[offset.coerceIn(0, transformedLen)]
        }
        return TransformedText(out, mapping)
    }
}

/**
 * Controller state for the single active outline editor, allowing keyboard toolbar actions
 * (insert `@`, insert inline newline, flush pending edits) without stealing focus.
 */
class TodayActiveEditorController {
    internal var flushNow: (() -> Unit)? = null
    internal var insertAt: (() -> Unit)? = null
    internal var insertNewline: (() -> Unit)? = null
    var currentCaretOffset: Int = 0
        internal set
    var selectedMention: TodayMentionRef? = null
        internal set

    fun flushPendingEditNow() { flushNow?.invoke() }
    fun insertAtTrigger() { insertAt?.invoke() }
    fun insertInlineNewline() { insertNewline?.invoke() }
}

/**
 * Single active text editor mounted only on the currently edited Today node.
 * Handles:
 * - Debounced LoroText sync (200 ms) + immediate flush on structural command / blur
 * - Enter -> split / enterOnEmpty (while toolbar Line Break inserts literal `\n`)
 * - Backspace at offset 0 -> onMergeWithPrevious (the screen first clears a to-do)
 * - Two-step atomic mention highlight-then-delete on Backspace
 * - Multi-line / `lody://session` link paste interception
 * - `@` / `＠` mention trigger detection
 */
@Composable
fun TodayActiveEditor(
    row: TodayNodeRow,
    initialCaretOffset: Int?,
    toEnd: Boolean,
    controller: TodayActiveEditorController,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    colors: TodayColors,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    /** Code nodes edit as plain multi-line text: Enter and pastes insert, nothing splits or merges. */
    codeMode: Boolean = false,
    onCommitEdit: (text: String, mentions: List<TodayMentionRef>, caret: Int) -> Unit,
    onSplit: (offset: Int) -> Unit,
    onEnterOnEmpty: () -> Unit,
    onMergeWithPrevious: () -> Unit,
    onPasteText: (offset: Int, pasted: String) -> Unit,
    onSelectedMentionChanged: (TodayMentionRef?) -> Unit,
    onMentionTriggerChanged: (TodayRichTextCodec.MentionTrigger?) -> Unit,
) {
    val missingTitle = stringResource(R.string.today_mention_session_missing)
    val unknownMember = stringResource(R.string.today_mention_unknown_member)
    val unsupportedTitle = stringResource(R.string.today_mention_unsupported)
    val focusRequester = remember { FocusRequester() }

    val startCaret = remember(row.id, initialCaretOffset, toEnd) {
        if (toEnd || initialCaretOffset == null) row.text.length else initialCaretOffset.coerceIn(0, row.text.length)
    }
    var fieldValue by remember(row.id) {
        mutableStateOf(TextFieldValue(row.text, TextRange(startCaret)))
    }
    var localMentions by remember(row.id) { mutableStateOf(row.mentions) }
    var dirty by remember(row.id) { mutableStateOf(false) }
    var allowNextNewline by remember(row.id) { mutableStateOf(false) }

    // Apply external updates (e.g. remote CRDT edit, undo/redo, mention insertion) when not dirty.
    LaunchedEffect(row.id, row.text, row.mentions) {
        if (!dirty && (fieldValue.text != row.text || localMentions != row.mentions)) {
            val nextCaret = fieldValue.selection.end.coerceIn(0, row.text.length)
            fieldValue = TextFieldValue(row.text, TextRange(nextCaret))
            localMentions = row.mentions
        }
    }

    // Apply explicit caret jumps (e.g. after split, merge, undo/redo, mention insert).
    LaunchedEffect(row.id, initialCaretOffset, toEnd) {
        val target = if (toEnd) fieldValue.text.length else (initialCaretOffset ?: fieldValue.selection.end).coerceIn(0, fieldValue.text.length)
        if (fieldValue.selection.start != target || fieldValue.selection.end != target) {
            fieldValue = fieldValue.copy(selection = TextRange(target))
        }
        focusRequester.requestFocus()
    }

    // Notify mention selection & `@` trigger state.
    val selectedMentionOffset = remember(fieldValue.text, fieldValue.selection, localMentions) {
        val sel = fieldValue.selection
        if (sel.length == 1) {
            TodayRichTextCodec.mentionAt(fieldValue.text, localMentions, sel.min)?.start
        } else null
    }
    LaunchedEffect(selectedMentionOffset, localMentions) {
        val mention = selectedMentionOffset?.let { off -> localMentions.firstOrNull { it.start == off } }
        controller.selectedMention = mention
        onSelectedMentionChanged(mention)
    }
    LaunchedEffect(fieldValue.text, fieldValue.selection, fieldValue.composition) {
        controller.currentCaretOffset = fieldValue.selection.end
        if (!codeMode && fieldValue.composition == null && fieldValue.selection.collapsed) {
            onMentionTriggerChanged(TodayRichTextCodec.detectMentionTrigger(fieldValue.text, fieldValue.selection.end))
        } else {
            onMentionTriggerChanged(null)
        }
    }

    // Debounced commit while typing (only when IME composition is closed).
    LaunchedEffect(dirty, fieldValue.text, localMentions, fieldValue.composition) {
        if (!dirty || fieldValue.composition != null) return@LaunchedEffect
        delay(180L)
        dirty = false
        onCommitEdit(fieldValue.text, localMentions, fieldValue.selection.end)
    }

    fun flush() {
        if (dirty) {
            dirty = false
            onCommitEdit(fieldValue.text, localMentions, fieldValue.selection.end)
        }
    }

    // Wire controller hooks.
    LaunchedEffect(row.id) {
        controller.flushNow = { flush() }
        controller.insertAt = {
            val cur = fieldValue
            val start = cur.selection.min.coerceIn(0, cur.text.length)
            val end = cur.selection.max.coerceIn(0, cur.text.length)
            val nextText = cur.text.substring(0, start) + "@" + cur.text.substring(end)
            val nextMentions = TodayRichTextCodec.reconcileMentions(cur.text, localMentions, nextText)
            localMentions = nextMentions
            fieldValue = TextFieldValue(nextText, TextRange(start + 1))
            dirty = true
        }
        controller.insertNewline = {
            allowNextNewline = true
            val cur = fieldValue
            val start = cur.selection.min.coerceIn(0, cur.text.length)
            val end = cur.selection.max.coerceIn(0, cur.text.length)
            val nextText = cur.text.substring(0, start) + "\n" + cur.text.substring(end)
            val nextMentions = TodayRichTextCodec.reconcileMentions(cur.text, localMentions, nextText)
            localMentions = nextMentions
            fieldValue = TextFieldValue(nextText, TextRange(start + 1))
            dirty = true
            allowNextNewline = false
        }
    }

    val visualTransformation = remember(localMentions, selectedMentionOffset, snapshot, members, colors, row.todo) {
        TodayEditorVisualTransformation(
            mentions = localMentions,
            selectedMentionOffset = selectedMentionOffset,
            resolveLabel = { m ->
                when (m.kind) {
                    "session" -> {
                        val resolved = TodaySessionStatusResolver.resolve(m.id, snapshot, missingTitle)
                        val muted = resolved.status == TodaySessionStatus.SettledOrArchived || resolved.status == TodaySessionStatus.Missing
                        resolved.title to muted
                    }
                    "member" -> {
                        val name = members[m.id]?.name?.ifBlank { null } ?: unknownMember
                        "@$name" to false
                    }
                    else -> unsupportedTitle to true
                }
            },
            colors = colors,
            isDone = row.todo == TodayTodo.Done,
        )
    }

    val doneColor = if (row.todo == TodayTodo.Done) colors.tertiaryLabel else colors.label

    var fieldLayout by remember { mutableStateOf<TextLayoutResult?>(null) }

    BasicTextField(
        value = fieldValue,
        onValueChange = { next ->
            val prev = fieldValue
            // While IME composition is active, accept text without triggering Enter/Backspace outline ops.
            if (next.composition != null) {
                localMentions = TodayRichTextCodec.reconcileMentions(prev.text, localMentions, next.text)
                fieldValue = next
                dirty = true
                return@BasicTextField
            }
            // Detect single newline typed by soft keyboard -> split or enterOnEmpty.
            if (!codeMode && !allowNextNewline && next.text.length == prev.text.length + 1 && prev.selection.collapsed) {
                val insPos = prev.selection.start.coerceIn(0, prev.text.length)
                if (insPos < next.text.length && next.text[insPos] == '\n') {
                    flush()
                    if (prev.text.isEmpty()) {
                        onEnterOnEmpty()
                    } else {
                        onSplit(insPos)
                    }
                    return@BasicTextField
                }
            }
            // Detect atomic mention two-step delete: backspace immediately after U+FFFC first selects it.
            if (next.text.length == prev.text.length - 1 && prev.selection.collapsed && prev.selection.start > 0) {
                val deletedIndex = prev.selection.start - 1
                if (deletedIndex in prev.text.indices && prev.text[deletedIndex] == TodayRichTextCodec.MENTION_CHAR) {
                    fieldValue = prev.copy(selection = TextRange(deletedIndex, deletedIndex + 1))
                    return@BasicTextField
                }
            }
            // Detect multi-line paste or same-workspace lody://session link paste.
            val delta = next.text.length - prev.text.length
            if (delta > 1 && !codeMode) {
                val start = prev.selection.min.coerceIn(0, prev.text.length)
                val end = (start + delta + prev.selection.length).coerceIn(start, next.text.length)
                val inserted = next.text.substring(start, end)
                if ('\n' in inserted || inserted.contains("lody://", ignoreCase = true)) {
                    flush()
                    onPasteText(start, inserted)
                    return@BasicTextField
                }
            }
            val textChanged = next.text != prev.text
            if (textChanged) {
                localMentions = TodayRichTextCodec.reconcileMentions(prev.text, localMentions, next.text)
                dirty = true
            }
            fieldValue = next
        },
        textStyle = if (codeMode) LodyTheme.typography.code.copy(color = colors.label) else textStyle.copy(color = doneColor),
        cursorBrush = SolidColor(colors.accent),
        visualTransformation = visualTransformation,
        onTextLayout = { fieldLayout = it },
        decorationBox = { inner ->
            Box(modifier = Modifier.drawInlineTextPills { fieldLayout }) {
                inner()
            }
        },
        keyboardOptions = if (codeMode) {
            KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
        } else {
            KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
        },
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { event ->
                if (!codeMode && event.type == KeyEventType.KeyDown && event.key == Key.Backspace) {
                    if (fieldValue.composition == null && fieldValue.selection.collapsed && fieldValue.selection.start == 0) {
                        flush()
                        onMergeWithPrevious()
                        return@onPreviewKeyEvent true
                    }
                }
                false
            },
    )
}

/**
 * One outline row in Today stream or Focus view, following TodayIndentMetrics 1:1.
 */
@Composable
fun TodayOutlineRow(
    date: String,
    row: TodayNodeRow,
    isEditing: Boolean,
    isBlockSelected: Boolean,
    isMultiSelecting: Boolean,
    highlightedGuideDepth: Int?,
    editorController: TodayActiveEditorController,
    initialCaretOffset: Int?,
    caretToEnd: Boolean,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onTapTreeSlot: () -> Unit,
    onTapTodo: () -> Unit,
    onTapProse: (modelOffset: Int) -> Unit,
    onTapSessionMention: (sessionId: String) -> Unit,
    onTapMemberMention: (userId: String) -> Unit,
    onLongPress: (() -> Unit)? = null,
    onCommitEdit: (text: String, mentions: List<TodayMentionRef>, caret: Int) -> Unit,
    onSplit: (offset: Int) -> Unit,
    onEnterOnEmpty: () -> Unit,
    onMergeWithPrevious: () -> Unit,
    onPasteText: (offset: Int, pasted: String) -> Unit,
    onSelectedMentionChanged: (TodayMentionRef?) -> Unit,
    onMentionTriggerChanged: (TodayRichTextCodec.MentionTrigger?) -> Unit,
) {
    val density = LocalDensity.current
    val textLeadingDp = TodayIndentMetrics.textLeadingXDp(row.depth, row.todo != null).dp
    val treeHit = TodayIndentMetrics.treeHitRangeDp(row.depth)
    val todoHit = TodayIndentMetrics.todoHitRangeDp(row.depth)
    val treeCenterDp = TodayIndentMetrics.treeCenterXDp(row.depth)
    val todoLeadingDp = TodayIndentMetrics.todoVisualLeadingXDp(row.depth)
    val guides = remember(row.depth) { TodayIndentMetrics.guidePositionsDp(row.depth) }
    val showBullet = !row.isEmptyLeaf || isEditing || isBlockSelected
    val bodyStyle = LodyTheme.typography.body.copy(fontSize = 16.sp, lineHeight = 23.sp)
    val foldDesc = stringResource(if (row.collapsed) R.string.today_action_expand else R.string.today_action_collapse)
    val focusDesc = stringResource(R.string.today_action_focus_node)
    val todoDesc = stringResource(if (row.todo == TodayTodo.Done) R.string.today_todo_done else R.string.today_todo_open)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TodayIndentMetrics.SINGLE_LINE_ROW_HEIGHT_DP.dp)
            .background(if (isBlockSelected) colors.blockSelectionFill else Color.Transparent)
            .drawBehind {
                // 1px vertical hierarchy guide lines through parent tree marker centers.
                guides.forEachIndexed { level, xDp ->
                    val x = with(density) { xDp.dp.toPx() }
                    val isHighlighted = highlightedGuideDepth != null && level == highlightedGuideDepth
                    drawLine(
                        color = if (isHighlighted) colors.accent else colors.separator,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = if (isHighlighted) 1.5.dp.toPx() else 1f,
                    )
                }
            },
    ) {
        // Column 1: Tree slot (bullet `•` for leaf, linear chevron `▸`/`▾` for parent).
        Box(
            modifier = Modifier
                .offset(x = treeHit.first.dp)
                .width(treeHit.second.dp)
                .height(TodayIndentMetrics.HIT_SLOT_HEIGHT_DP.dp)
                .clickable(role = Role.Button, onClick = onTapTreeSlot)
                .semantics {
                    contentDescription = if (row.hasChildren) foldDesc else focusDesc
                },
        ) {
            val markerLocalX = (treeCenterDp - treeHit.first).dp
            if (row.hasChildren) {
                Canvas(
                    Modifier
                        .offset(x = markerLocalX - 7.dp, y = (TodayIndentMetrics.MARKER_CENTER_Y_DP - 7f).dp)
                        .size(14.dp),
                ) {
                    val stroke = 1.6.dp.toPx()
                    val path = Path().apply {
                        if (row.collapsed) {
                            // Right-pointing chevron `▸`
                            moveTo(size.width * 0.36f, size.height * 0.24f)
                            lineTo(size.width * 0.68f, size.height * 0.50f)
                            lineTo(size.width * 0.36f, size.height * 0.76f)
                        } else {
                            // Down-pointing chevron `▾`
                            moveTo(size.width * 0.24f, size.height * 0.36f)
                            lineTo(size.width * 0.50f, size.height * 0.68f)
                            lineTo(size.width * 0.76f, size.height * 0.36f)
                        }
                    }
                    drawPath(
                        path = path,
                        color = colors.secondaryLabel,
                        style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            } else if (showBullet) {
                Canvas(
                    Modifier
                        .offset(x = markerLocalX - 3.dp, y = (TodayIndentMetrics.MARKER_CENTER_Y_DP - 3f).dp)
                        .size(6.dp),
                ) {
                    drawCircle(color = colors.secondaryLabel, radius = size.minDimension / 2f)
                }
            }
        }

        // Column 2: To-do checkbox (when row has todo state).
        if (row.todo != null) {
            val done = row.todo == TodayTodo.Done
            Box(
                modifier = Modifier
                    .offset(x = todoHit.first.dp)
                    .width(todoHit.second.dp)
                    .height(TodayIndentMetrics.HIT_SLOT_HEIGHT_DP.dp)
                    .clickable(role = Role.Checkbox, onClick = onTapTodo)
                    .semantics { contentDescription = todoDesc },
            ) {
                val boxLocalX = (todoLeadingDp - todoHit.first).dp
                Box(
                    modifier = Modifier
                        .offset(x = boxLocalX, y = (TodayIndentMetrics.MARKER_CENTER_Y_DP - 9f).dp)
                        .size(TodayIndentMetrics.TODO_VISUAL_SIZE_DP.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (done) colors.checkboxDoneFill else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color = if (done) Color.Transparent else colors.tertiaryLabel,
                            shape = RoundedCornerShape(5.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done) {
                        Icon(
                            LodyIcons.Check,
                            contentDescription = null,
                            tint = colors.secondaryLabel,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }

        // Column 3: Content (static rich text, code or table in browse mode, or the single active editor),
        // then the node's image.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = textLeadingDp,
                    end = TodayIndentMetrics.TRAILING_PADDING_DP.dp,
                    top = TodayIndentMetrics.ROW_VERTICAL_PADDING_DP.dp,
                    bottom = TodayIndentMetrics.ROW_VERTICAL_PADDING_DP.dp,
                ),
        ) {
            val browseText: @Composable () -> Unit = {
                TodayBrowseRichText(
                    text = row.text,
                    mentions = row.mentions,
                    isDone = row.todo == TodayTodo.Done,
                    snapshot = snapshot,
                    members = members,
                    colors = colors,
                    textStyle = bodyStyle,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
                    onTapProse = onTapProse,
                    onTapSessionMention = onTapSessionMention,
                    onTapMemberMention = onTapMemberMention,
                    onLongPress = onLongPress,
                )
            }
            when {
                // Tables are read-only on native: their structure is edited on desktop and Web.
                isEditing && !isMultiSelecting && row.kind != TodayNodeKind.Table -> TodayActiveEditor(
                    row = row,
                    initialCaretOffset = initialCaretOffset,
                    toEnd = caretToEnd,
                    controller = editorController,
                    snapshot = snapshot,
                    members = members,
                    colors = colors,
                    textStyle = bodyStyle,
                    codeMode = row.kind == TodayNodeKind.Code,
                    onCommitEdit = onCommitEdit,
                    onSplit = onSplit,
                    onEnterOnEmpty = onEnterOnEmpty,
                    onMergeWithPrevious = onMergeWithPrevious,
                    onPasteText = onPasteText,
                    onSelectedMentionChanged = onSelectedMentionChanged,
                    onMentionTriggerChanged = onMentionTriggerChanged,
                )
                row.kind == TodayNodeKind.Code -> TodayCodeBlockView(
                    text = row.text,
                    lang = row.lang,
                    colors = colors,
                    onTapCode = onTapProse,
                    onLongPress = onLongPress,
                )
                row.kind == TodayNodeKind.Table -> {
                    // Text that is not a GFM table shows as text.
                    val table = remember(row) { todayTableOf(row) }
                    if (table != null) TodayTableView(table = table, colors = colors, onLongPress = onLongPress) else browseText()
                }
                else -> browseText()
            }
            row.image?.let { image ->
                TodayRowImageView(
                    date = date,
                    nodeId = row.id,
                    image = image,
                    colors = colors,
                    modifier = Modifier.padding(top = 6.dp),
                    onLongPress = onLongPress,
                )
            }
        }
    }
}
