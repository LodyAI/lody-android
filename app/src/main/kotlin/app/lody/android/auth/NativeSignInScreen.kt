package app.lody.android.auth

import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyBreakpoint
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMotion
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyAnimationsEnabled
import app.lody.android.designsystem.lodyNight
import app.lody.android.designsystem.lodyTactilePress
import app.lody.android.firstrun.FirstRunPrimaryButton
import kotlinx.coroutines.Job

private enum class LoginView { Providers, Email }

/** What the last email request was for, so a sent mail reads as "Next steps" or a reset notice. */
private enum class MailRequest { None, Verification, Reset }

/** The jellyfish takes up to about half the page, and gives way to the column below it down to its minimum. */
private const val VISUAL_FRACTION = 0.52f
private val VisualMin = 200.dp
private val VisualMax = 440.dp
/** Below this the email form drops its description, so the submit button stays above the keyboard. */
private const val SHORT_PAGE_DP = 740
private val MethodMax = 64.dp
private val MethodGap = 10.dp
private val MethodMark = 22.dp
private val VerificationMark = 48.dp

/**
 * Native sign-in, kept in step with iOS `OnboardingController`: the jellyfish drawn on the page
 * itself, then a bottom-anchored column with the title, one row of equal method squares and the
 * legal notice. Email replaces the row in place, at the top of the page, and folds the visual away.
 */
@Composable
internal fun NativeSignInScreen(state: AuthState, account: AccountController, activity: Activity) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    // Passwords are intentionally not saveable: no Bundle, disk, or process restoration.
    var password by remember { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf(LoginView.Providers) }
    var register by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf<LoginForm.Problem?>(null) }
    var started by remember { mutableStateOf<LastLoginMethod?>(null) }
    var mail by remember { mutableStateOf(MailRequest.None) }
    var sentTo by remember { mutableStateOf("") }
    var googleJob by remember { mutableStateOf<Job?>(null) }
    val lastUsed = remember { LastLoginMethod.read(context) }
    val working = state.busy || state.browserPending

    // The method that installed the account is remembered once the page goes away signed in.
    val currentStarted by rememberUpdatedState(started)
    DisposableEffect(activity) {
        onDispose {
            googleJob?.cancel()
            val method = currentStarted
            if (method != null && account.state.value.account != null) LastLoginMethod.write(context, method)
        }
    }
    BackHandler(working) { account.cancel() }
    fun leaveEmail() { focus.clearFocus(); view = LoginView.Providers; password = ""; problem = null; mail = MailRequest.None }
    BackHandler(!working && view == LoginView.Email) { leaveEmail() }

    fun browser(provider: BrowserProvider) {
        started = LastLoginMethod.of(provider); problem = null; mail = MailRequest.None
        account.browser(provider) { url ->
            try { CustomTabsIntent.Builder().build().launchUrl(activity, Uri.parse(url)) }
            catch (_: ActivityNotFoundException) { throw AuthFailure("browser_unavailable") }
        }
    }
    fun google() {
        started = LastLoginMethod.Google; problem = null; mail = MailRequest.None
        googleJob = account.google { googleIdToken(activity, it) }
    }
    fun submitEmail() {
        val found = LoginForm.problem(register, name, email, password)
        problem = found
        if (found != null) return
        focus.clearFocus()
        started = LastLoginMethod.Email
        val address = email.trim().lowercase()
        if (register) { mail = MailRequest.Verification; sentTo = address; account.register(name, address, password) }
        else { mail = MailRequest.None; account.login(address, password) }
        password = ""
    }
    fun resend() {
        val address = email.trim()
        if (!LoginForm.isEmail(address)) { problem = LoginForm.Problem.EmailInvalid; return }
        problem = null; mail = MailRequest.Verification; sentTo = address; password = ""
        account.sendVerification(address)
    }
    fun reset() {
        val address = email.trim()
        if (!LoginForm.isEmail(address)) { problem = LoginForm.Problem.EmailInvalid; return }
        problem = null; mail = MailRequest.Reset; password = ""
        account.requestReset(address)
    }

    val verifying = view == LoginView.Email && mail == MailRequest.Verification && !working &&
        (state.notice == "verify_email" || state.notice == "email_sent")
    val error: String? = problem?.let { stringResource(problemText(it)) }
        ?: state.failure?.let { stringResource(authError(it)) }
    val notice: String? = if (!verifying && mail == MailRequest.Reset && state.notice == "email_sent") stringResource(R.string.auth_email_sent) else null

    LaunchedEffect(error) { if (error != null) haptics.performHapticFeedback(HapticFeedbackType.Reject) }

    val configuration = LocalConfiguration.current
    val landscape = configuration.screenHeightDp < 600 && configuration.screenWidthDp > configuration.screenHeightDp
    val emailOpen = view == LoginView.Email
    val folded = emailOpen || landscape
    val animates = remember { lodyAnimationsEnabled() }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(colors.bgBase)
                .padding(top = max(LodySpacing.md, WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()))
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))),
        ) {
            val page = maxHeight
            // The providers column's own height, so a short page takes from the visual before it scrolls.
            var columnHeight by remember { mutableStateOf(0.dp) }
            // Only the column moves during the fold. The surface keeps its size, because resizing a
            // SurfaceView every frame makes the main thread wait for its GL thread.
            val visualHeight = min(page * VISUAL_FRACTION, page - columnHeight).coerceIn(VisualMin, VisualMax)
            val fold = animateFloatAsState(
                if (folded) 0f else 1f, tween(if (animates) LodyMotion.slowMillis else 0, easing = LodyMotion.standard), label = "visual-fold",
            )
            val unfolded by remember { derivedStateOf { fold.value >= 1f } }
            // The jellyfish builds itself once; on a recreated page it is simply there.
            var entered by rememberSaveable { mutableStateOf(false) }
            // Folded, it stays paused under the cover: a new surface would leave a gap on the way back.
            // It waits for the column's height: resizing it would cut the entrance short.
            if (!landscape && (columnHeight > 0.dp || emailOpen)) {
                LoginVisual(animating = !folded && unfolded, skipsEntrance = emailOpen, entrance = !entered, onEntrance = { entered = true }, activity = activity, Modifier.fillMaxWidth().height(visualHeight))
                Box(Modifier.fillMaxWidth().height(visualHeight).drawBehind { drawRect(colors.bgBase, alpha = 1 - fold.value) })
            }
            // Each view fades in where it lands; the one shown first is simply there.
            var arrived by remember { mutableStateOf(view) }
            val content = remember(view) { Animatable(if (view == arrived || !animates) 1f else 0f) }
            LaunchedEffect(view) {
                arrived = view
                content.animateTo(1f, tween(LodyMotion.slowMillis, easing = LodyMotion.standard))
            }
            Column(
                Modifier.fillMaxWidth().height(if (folded) page else page - visualHeight)
                    .graphicsLayer { translationY = if (landscape) 0f else visualHeight.toPx() * fold.value }
                    .background(colors.bgBase)
                    .then(if (emailOpen) Modifier.imePadding() else Modifier)
                    .verticalScroll(rememberScrollState()),
                // An email form stays where it is when the keyboard opens.
                verticalArrangement = if (emailOpen) Arrangement.Top else Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.widthIn(max = LodyBreakpoint.medium).fillMaxWidth()
                        .onSizeChanged { if (!emailOpen) columnHeight = with(density) { it.height.toDp() } }
                        .padding(horizontal = LodySpacing.xxl)
                        .padding(top = if (emailOpen) LodySpacing.xs else LodySpacing.xxl, bottom = LodySpacing.xxl)
                        .graphicsLayer { alpha = content.value },
                ) {
                    val title = when {
                        !emailOpen -> R.string.login_title
                        verifying -> R.string.login_verification_title
                        register -> R.string.login_create_title
                        else -> R.string.login_email_title
                    }
                    val description = when {
                        !emailOpen -> R.string.login_description
                        verifying || configuration.screenHeightDp < SHORT_PAGE_DP -> null
                        register -> R.string.login_create_description
                        else -> R.string.login_email_description
                    }
                    if (emailOpen) {
                        LodyRoundGlassButton(
                            LodyIcons.Back, stringResource(R.string.login_back),
                            { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); leaveEmail() },
                            Modifier.offset(x = -LodySpacing.sm).padding(bottom = LodySpacing.lg),
                            fillAlpha = LodyOpacity.glassControlFill, enabled = !working,
                        )
                    }
                    BasicText(stringResource(title), Modifier.semantics { heading() }, style = LodyTheme.typography.largeTitle.copy(color = colors.textPrimary))
                    if (description != null) BasicText(
                        stringResource(description), Modifier.padding(top = LodySpacing.sm),
                        style = LodyTheme.typography.body.copy(color = colors.textSecondary),
                    )
                    Spacer(Modifier.height(LodySpacing.xxl))
                    if (error != null) Banner(error, colors.dangerDefault, colors.dangerDefault.copy(alpha = 0.06f), colors.dangerDefault.copy(alpha = 0.3f))
                    if (notice != null) Banner(notice, colors.textSecondary, colors.fillTertiary, colors.borderSubtle)
                    when {
                        !emailOpen -> MethodRow(
                            working, started, lastUsed,
                        ) { method ->
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            when (method) {
                                LastLoginMethod.GitHub -> browser(BrowserProvider.GitHub)
                                LastLoginMethod.Google -> google()
                                LastLoginMethod.Apple -> browser(BrowserProvider.Apple)
                                LastLoginMethod.Discord -> browser(BrowserProvider.Discord)
                                LastLoginMethod.Email -> { problem = null; mail = MailRequest.None; view = LoginView.Email }
                            }
                        }
                        verifying -> VerificationPanel(sentTo, state.busy, onResend = { resend() }, onReset = { reset() }, onBack = { leaveEmail() })
                        else -> EmailPanel(
                            register = register, name = name, email = email, password = password, busy = working,
                            submitting = working && started == LastLoginMethod.Email,
                            offerResend = !register && state.failure != null && problem == null,
                            onName = { name = it.take(200); problem = null },
                            onEmail = { email = it.take(254); problem = null },
                            onPassword = { password = it.take(128); problem = null },
                            onSubmit = { submitEmail() }, onForgot = { reset() }, onResend = { resend() },
                            onToggle = { register = !register; password = ""; problem = null },
                        )
                    }
                    if (!verifying) {
                        Spacer(Modifier.height(LodySpacing.xxxl))
                        // The legal notice has done its part once a method is under way.
                        if (working && !emailOpen) PendingNotice(state.browserPending) { account.cancel() } else Legal()
                    }
                }
            }
        }
    }
}

private fun problemText(problem: LoginForm.Problem): Int = when (problem) {
    LoginForm.Problem.EmailInvalid -> R.string.login_email_invalid
    LoginForm.Problem.PasswordEmpty -> R.string.login_password_empty
    LoginForm.Problem.NameRequired -> R.string.login_name_required
    LoginForm.Problem.PasswordTooShort -> R.string.login_password_too_short
    LoginForm.Problem.PasswordTooLong -> R.string.login_password_too_long
    LoginForm.Problem.PasswordComplexity -> R.string.login_password_complexity
}

@Composable
private fun LoginVisual(
    animating: Boolean,
    skipsEntrance: Boolean,
    entrance: Boolean,
    onEntrance: () -> Unit,
    activity: Activity,
    modifier: Modifier,
) {
    val colors = LodyTheme.colors
    val palette = LoginJellyfishView.Palette(
        page = colors.bgBase.toArgb(), ink = colors.textPrimary.toArgb(),
        tentacle = (if (lodyNight()) colors.accentDefault else colors.accentSolid).toArgb(), tip = colors.accentDefault.toArgb(),
    )
    val owner = activity as? LifecycleOwner
    var surface by remember { mutableStateOf<LoginJellyfishView?>(null) }
    DisposableEffect(owner, surface) {
        val view = surface ?: return@DisposableEffect onDispose {}
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                else -> Unit
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer); view.onPause() }
    }
    AndroidView(
        factory = {
            LoginJellyfishView(it, entrance, onEntrance).also { view ->
                view.setPalette(palette)
                view.setAnimating(animating)
                surface = view
            }
        },
        update = { view ->
            view.setPalette(palette)
            if (skipsEntrance) view.skipEntrance()
            view.setAnimating(animating)
        },
        modifier = modifier,
    )
}

@Composable
private fun Banner(text: String, ink: Color, fill: Color, edge: Color) {
    val shape = RoundedCornerShape(LodyRadius.md)
    BasicText(
        text,
        Modifier.padding(bottom = LodySpacing.xxl).fillMaxWidth().clip(shape).background(fill).border(LodyStroke.default, edge, shape).padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = LodyTheme.typography.footnote.copy(color = ink),
    )
}

/** One row of equal squares: a method is a choice, not a recommendation. */
@Composable
private fun MethodRow(working: Boolean, started: LastLoginMethod?, lastUsed: LastLoginMethod?, onPick: (LastLoginMethod) -> Unit) {
    val colors = LodyTheme.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        BasicText(
            stringResource(if (working) R.string.login_loading else R.string.login_continue_with),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = LodyTheme.typography.footnote.copy(color = colors.textSecondary),
        )
        val methods = LastLoginMethod.entries
        Row(Modifier.widthIn(max = MethodMax * methods.size + MethodGap * (methods.size - 1)), horizontalArrangement = Arrangement.spacedBy(MethodGap)) {
            for (method in methods) MethodButton(
                method, Modifier.weight(1f).aspectRatio(1f),
                enabled = !working, working = working && started == method, lastUsed = method == lastUsed,
            ) { onPick(method) }
        }
    }
}

/** An outlined method mark. The one used last time has an ink edge; the one under way shows a spinner. */
@Composable
private fun MethodButton(
    method: LastLoginMethod, modifier: Modifier, enabled: Boolean, working: Boolean, lastUsed: Boolean, onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(LodyRadius.lg)
    val name = stringResource(when (method) {
        LastLoginMethod.GitHub -> R.string.login_github
        LastLoginMethod.Google -> R.string.login_google
        LastLoginMethod.Apple -> R.string.login_apple
        LastLoginMethod.Discord -> R.string.login_discord
        LastLoginMethod.Email -> R.string.login_email
    })
    val label = if (lastUsed) "$name, ${stringResource(R.string.login_last_used)}" else name
    Box(
        modifier.lodyTactilePress(interaction, pressedScale = 0.95f, enabled = enabled)
            .alpha(if (enabled) 1f else 0.5f).clip(shape)
            .background(if (pressed) colors.fillPressed else Color.Transparent)
            .border(if (lastUsed) LodyStroke.strong else LodyStroke.default, if (lastUsed) colors.textPrimary else colors.borderDefault, shape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (working) CircularProgressIndicator(Modifier.size(LodyIconSize.md), color = colors.textPrimary, strokeWidth = LodyStroke.focus)
        else Icon(
            when (method) {
                LastLoginMethod.GitHub -> rememberVectorPainter(LodyIcons.Github)
                LastLoginMethod.Google -> painterResource(R.drawable.lody_login_google)
                LastLoginMethod.Apple -> painterResource(R.drawable.lody_login_apple)
                LastLoginMethod.Discord -> painterResource(R.drawable.lody_login_discord)
                LastLoginMethod.Email -> rememberVectorPainter(LodyIcons.Mail)
            },
            null, Modifier.size(MethodMark), tint = colors.textPrimary,
        )
    }
}

/** While another app holds the sign-in: what to do there, and the way out. */
@Composable
private fun PendingNotice(browserPending: Boolean, onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.lg)) {
        BasicText(
            if (browserPending) stringResource(R.string.auth_browser_pending) else "", Modifier.weight(1f),
            style = LodyTheme.typography.footnote.copy(color = LodyTheme.colors.textSecondary),
        )
        TextAction(stringResource(R.string.sign_in_cancel), strong = true, enabled = true, onClick = onCancel)
    }
}

@Composable
private fun EmailPanel(
    register: Boolean, name: String, email: String, password: String, busy: Boolean, submitting: Boolean, offerResend: Boolean,
    onName: (String) -> Unit, onEmail: (String) -> Unit, onPassword: (String) -> Unit,
    onSubmit: () -> Unit, onForgot: () -> Unit, onResend: () -> Unit, onToggle: () -> Unit,
) {
    val colors = LodyTheme.colors
    val emailFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { emailFocus.requestFocus() } }
    var reveal by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        AnimatedVisibility(register, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            LoginField(
                stringResource(R.string.login_name_label), name, onName, stringResource(R.string.login_name_placeholder), !busy,
                KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next, capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words),
                KeyboardActions(onNext = { emailFocus.requestFocus() }), Modifier.padding(bottom = LodySpacing.md),
            )
        }
        LoginField(
            stringResource(R.string.login_email_label), email, onEmail, stringResource(R.string.login_email_placeholder), !busy,
            KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            KeyboardActions(onNext = { passwordFocus.requestFocus() }), Modifier.padding(bottom = LodySpacing.md), focus = emailFocus,
        )
        LoginField(
            stringResource(R.string.login_password_label), password, onPassword,
            stringResource(if (register) R.string.login_password_create_placeholder else R.string.login_password_placeholder), !busy,
            KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            KeyboardActions(onGo = { onSubmit() }), focus = passwordFocus,
            transformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                val label = stringResource(if (reveal) R.string.login_hide_password else R.string.login_show_password)
                Box(
                    Modifier.size(LodySize.touchTarget).clickable(role = Role.Button, onClickLabel = label) { reveal = !reveal }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) { Icon(if (reveal) LodyIcons.EyeOff else LodyIcons.Eye, null, Modifier.size(LodyIconSize.sm), tint = colors.textSecondary) }
            },
        )
        AnimatedVisibility(!register, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                TextAction(stringResource(R.string.login_forgot_password), strong = false, enabled = !busy, onClick = onForgot)
            }
        }
        Spacer(Modifier.height(if (register) LodySpacing.lg else LodySpacing.xs))
        FirstRunPrimaryButton(
            stringResource(when {
                submitting && register -> R.string.login_creating_account
                submitting -> R.string.login_loading
                register -> R.string.login_create_account
                else -> R.string.login_sign_in
            }),
            onSubmit, enabled = !busy, loading = submitting, trailing = LodyIcons.ArrowRight,
        )
        if (offerResend) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextAction(stringResource(R.string.login_resend_verification), strong = false, enabled = !busy, onClick = onResend)
            }
        }
        Spacer(Modifier.height(LodySpacing.sm))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                stringResource(if (register) R.string.login_have_account else R.string.login_no_account),
                style = LodyTheme.typography.footnote.copy(color = colors.textSecondary),
            )
            TextAction(
                stringResource(if (register) R.string.login_sign_in_link else R.string.login_create_account),
                strong = true, enabled = !busy, onClick = onToggle,
            )
        }
    }
}

@Composable
private fun VerificationPanel(
    address: String, busy: Boolean, onResend: () -> Unit, onReset: () -> Unit, onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(VerificationMark).clip(CircleShape).background(colors.fillSecondary), contentAlignment = Alignment.Center) {
            Icon(LodyIcons.Mail, null, Modifier.size(LodyIconSize.lg), tint = colors.textPrimary)
        }
        Spacer(Modifier.height(LodySpacing.md))
        val body = stringResource(R.string.login_verification_body, address)
        val start = body.indexOf(address)
        BasicText(
            buildAnnotatedString {
                append(body)
                if (address.isNotEmpty() && start >= 0) addStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.W500), start, start + address.length)
            },
            Modifier.fillMaxWidth(),
            style = LodyTheme.typography.callout.copy(color = colors.textSecondary, textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(LodySpacing.lg))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(stringResource(R.string.login_new_email_account), style = LodyTheme.typography.footnote.copy(color = colors.textSecondary))
            TextAction(stringResource(R.string.login_resend), strong = true, enabled = !busy, onClick = onResend)
        }
        TextAction(stringResource(R.string.login_set_password), strong = true, enabled = !busy, onClick = onReset)
        Box(Modifier.padding(vertical = LodySpacing.xs).width(LodySpacing.xxxl).height(LodyStroke.default).background(colors.borderSubtle))
        TextAction(stringResource(R.string.login_back_to_options), strong = false, enabled = !busy, onClick = onBack)
    }
}

internal fun legalPathPrefix(locale: java.util.Locale): String {
    val language = locale.language.lowercase(java.util.Locale.ROOT)
    if (language == "zh") {
        val traditional = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.uppercase(java.util.Locale.ROOT) in setOf("TW", "HK", "MO")
        return if (traditional) "/zh-hant" else "/zh"
    }
    return when (language) {
        "ja", "ko", "es", "fr", "ru" -> "/$language"
        else -> ""
    }
}

@Composable
private fun Legal() {
    val colors = LodyTheme.colors
    val prefix = legalPathPrefix(LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT)
    val terms = stringResource(R.string.login_terms)
    val privacy = stringResource(R.string.login_privacy)
    val text = stringResource(R.string.login_legal, terms, privacy)
    val links = TextLinkStyles(SpanStyle(color = colors.textSecondary, textDecoration = TextDecoration.Underline))
    val uri = LocalUriHandler.current
    val annotated = buildAnnotatedString {
        var cursor = 0
        val parts = listOf(terms to "$prefix/terms", privacy to "$prefix/privacy")
            .mapNotNull { (word, path) -> text.indexOf(word).takeIf { it >= 0 }?.let { Triple(it, word, path) } }
            .sortedBy { it.first }
        for ((at, word, path) in parts) {
            append(text.substring(cursor, at))
            withLink(LinkAnnotation.Url("https://lody.ai$path", links) { uri.openUri("https://lody.ai$path") }) { append(word) }
            cursor = at + word.length
        }
        append(text.substring(cursor))
    }
    BasicText(annotated, style = LodyTheme.typography.footnote.copy(color = colors.textSecondary))
}

/** An inline text action, as web's underline-on-hover text buttons, at least 44 dp tall. */
@Composable
private fun TextAction(label: String, strong: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    Box(
        Modifier.heightIn(min = LodySize.touchTarget).clip(RoundedCornerShape(LodyRadius.sm))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = LodySpacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        val style = LodyTheme.typography.footnote
        BasicText(
            label,
            style = style.copy(
                color = (if (strong) colors.textPrimary else colors.textSecondary).copy(alpha = if (enabled) 1f else 0.5f),
                fontWeight = if (strong) FontWeight.W500 else style.fontWeight,
            ),
        )
    }
}

internal fun authError(code: String): Int = when (code) {
    "unsupported_local_reset" -> R.string.auth_unsupported_local_reset
    "invalid_credentials" -> R.string.auth_invalid_credentials
    "email_not_verified" -> R.string.auth_verify_notice
    "email_in_use" -> R.string.auth_email_in_use
    "invalid_email" -> R.string.auth_invalid_email
    "invalid_password" -> R.string.auth_invalid_password
    "rate_limited" -> R.string.auth_rate_limited
    "network_unavailable" -> R.string.auth_network
    "not_configured" -> R.string.auth_not_configured
    "login_cancelled", "access_denied" -> R.string.auth_cancelled
    "browser_unavailable" -> R.string.auth_browser_unavailable
    "google_unavailable" -> R.string.auth_google_unavailable
    "auth_expired", "credentials_unavailable" -> R.string.auth_expired
    else -> R.string.auth_failed
}
