package app.lody.android.chat

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.SystemClock
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyBackdrop
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.images.LocalVideoCoverRequest
import app.lody.android.images.LocalVideoDurationCache
import app.lody.android.images.lodyImageLoader
import app.lody.android.runtime.ReadBackoffPolicy
import app.lody.android.runtime.isRetryableRead
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Target opened in the full-screen [SessionVideoPlayer]. */
sealed interface VideoPlayerTarget {
    /** Remote session video: downloaded (plaintext or E2EE) inside the player. */
    data class Remote(val ref: SessionFileRef) : VideoPlayerTarget

    /** Local video: `file://` (plaintext `chat-attachments/`) or `content://` (E2EE picker URI). */
    data class Local(val uri: Uri, val fileName: String, val mimeType: String) : VideoPlayerTarget
}

internal val VideoPlayerTarget.fileName: String
    get() = when (this) {
        is VideoPlayerTarget.Remote -> ref.fileName
        is VideoPlayerTarget.Local -> fileName
    }

internal val VideoPlayerTarget.mimeType: String
    get() = when (this) {
        is VideoPlayerTarget.Remote -> SessionFiles.mimeType(ref)
        is VideoPlayerTarget.Local -> mimeType.ifBlank { SessionFiles.mimeType(SessionFileRef("", fileName)) }
    }

internal val VideoPlayerTarget.isLocal: Boolean
    get() = this is VideoPlayerTarget.Local

internal val VideoSpeedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

internal fun formatPlaybackSpeed(speed: Float): String = when (speed) {
    0.5f -> "0.5x"
    0.75f -> "0.75x"
    1.0f -> "1.0x"
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    2.0f -> "2.0x"
    else -> String.format(Locale.US, "%.2gx", speed)
}

/**
 * Formats video duration in `mm:ss` (or `h:mm:ss` for >= 1h).
 * [zeroPadMinutes] is `true` for the player scrubber (`00:12 / 01:23`) and `false` for compact
 * thumbnail badges (`0:23`, `1:42`).
 */
internal fun formatVideoDuration(durationMs: Long, zeroPadMinutes: Boolean = false): String {
    val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else if (zeroPadMinutes) {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

internal enum class VideoPlayerScreenPhase {
    Downloading,
    RetryableDownloadError,
    PermanentError,
    Ready,
    PlaybackFailed,
}

internal fun resolveVideoPlayerScreenPhase(
    isLocal: Boolean,
    downloadState: AutoRefreshState<*, SessionFileError>?,
    hasPlaybackError: Boolean,
): VideoPlayerScreenPhase {
    if (!isLocal) {
        when (downloadState) {
            null, AutoRefreshState.Loading -> return VideoPlayerScreenPhase.Downloading
            is AutoRefreshState.Failed -> return if (downloadState.retryable) {
                VideoPlayerScreenPhase.RetryableDownloadError
            } else {
                VideoPlayerScreenPhase.PermanentError
            }
            is AutoRefreshState.Ready -> Unit
        }
    }
    return if (hasPlaybackError) VideoPlayerScreenPhase.PlaybackFailed else VideoPlayerScreenPhase.Ready
}

internal fun nextReplayOrToggleAction(playbackState: Int, isPlaying: Boolean): VideoControlAction = when {
    playbackState == Player.STATE_ENDED -> VideoControlAction.Replay
    isPlaying -> VideoControlAction.Pause
    else -> VideoControlAction.Play
}

internal enum class VideoControlAction { Play, Pause, Replay }

internal fun computeScrubberFraction(xPx: Float, widthPx: Float): Float {
    if (widthPx <= 0f) return 0f
    return (xPx / widthPx).coerceIn(0f, 1f)
}

internal fun computeScrubberPositionMs(fraction: Float, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    return (fraction.coerceIn(0f, 1f) * durationMs).toLong().coerceIn(0L, durationMs)
}

internal enum class LocalShareRoute { DirectContentUri, CopyToSessionFiles }

internal fun resolveLocalShareRoute(scheme: String?): LocalShareRoute =
    if (scheme == "file") LocalShareRoute.CopyToSessionFiles else LocalShareRoute.DirectContentUri

@OptIn(UnstableApi::class)
@Stable
internal class SessionVideoPlayerState(context: Context) {
    var isPlaying by mutableStateOf(false)
        private set
    var playbackState by mutableStateOf(Player.STATE_IDLE)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var videoAspectRatio by mutableFloatStateOf(0f)
        private set
    var playbackError by mutableStateOf<PlaybackException?>(null)
        private set
    var muted by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1.0f)
        private set

    private var loadedUri: Uri? = null

    val isEnded: Boolean get() = playbackState == Player.STATE_ENDED
    val isBuffering: Boolean get() = playbackState == Player.STATE_BUFFERING

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                this@SessionVideoPlayerState.isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                this@SessionVideoPlayerState.playbackState = state
                val dur = duration
                if (dur != C.TIME_UNSET && dur > 0L) durationMs = dur
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                val swap = videoSize.unappliedRotationDegrees == 90 || videoSize.unappliedRotationDegrees == 270
                val w = (if (swap) videoSize.height else videoSize.width) * videoSize.pixelWidthHeightRatio
                val h = (if (swap) videoSize.width else videoSize.height).toFloat()
                if (h > 0f) videoAspectRatio = w / h
            }

            override fun onPlayerError(error: PlaybackException) {
                this@SessionVideoPlayerState.playbackError = error
            }
        })
    }

    fun setSource(uri: Uri, mimeType: String?) {
        if (loadedUri == uri) return
        loadedUri = uri
        playbackError = null
        val item = MediaItem.Builder()
            .setUri(uri)
            .apply { mimeType?.takeIf { it.isNotBlank() }?.let { setMimeType(it) } }
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
    }

    fun togglePlayPause() {
        when (nextReplayOrToggleAction(playbackState, isPlaying)) {
            VideoControlAction.Replay -> replay()
            VideoControlAction.Pause -> player.pause()
            VideoControlAction.Play -> player.play()
        }
    }

    fun replay() {
        player.seekTo(0L)
        player.play()
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun setPlaybackSpeed(newSpeed: Float) {
        speed = newSpeed
        player.setPlaybackSpeed(newSpeed)
    }

    fun toggleMute() {
        muted = !muted
        player.volume = if (muted) 0f else 1f
    }

    /** Must run synchronously on the main thread before deleting any temporary directory. */
    fun release() {
        player.release()
    }
}

/**
 * Custom [TextureView] that proxies [setSurfaceTextureListener] without overwriting ExoPlayer's
 * internal listener and throttles [LodyBackdrop.invalidate] to ~30 fps when glass overlays are
 * visible, buffering, or actively scrubbing.
 */
private class BackdropSyncTextureView(context: Context) : TextureView(context) {
    var backdrop: LodyBackdrop? = null
    var syncEnabled: Boolean = false
    private var delegateListener: SurfaceTextureListener? = null
    private var lastInvalidateMs: Long = 0L

    private val proxyListener = object : SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            delegateListener?.onSurfaceTextureAvailable(surface, width, height)
            if (syncEnabled) backdrop?.invalidate()
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            delegateListener?.onSurfaceTextureSizeChanged(surface, width, height)
            if (syncEnabled) backdrop?.invalidate()
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean =
            delegateListener?.onSurfaceTextureDestroyed(surface) ?: true

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
            delegateListener?.onSurfaceTextureUpdated(surface)
            if (!syncEnabled) return
            val now = SystemClock.uptimeMillis()
            if (now - lastInvalidateMs >= BACKDROP_SYNC_INTERVAL_MS) {
                lastInvalidateMs = now
                backdrop?.invalidate()
            }
        }
    }

    init {
        super.setSurfaceTextureListener(proxyListener)
    }

    override fun setSurfaceTextureListener(listener: SurfaceTextureListener?) {
        delegateListener = listener
    }

    private companion object {
        const val BACKDROP_SYNC_INTERVAL_MS = 32L
    }
}

/** The conversation's local Outbox video player host; null outside a conversation. */
internal val LocalVideoPlayer = staticCompositionLocalOf<((VideoPlayerTarget.Local) -> Unit)?> { null }

/** Soft-black video stage (matches dark `bgBase`, never pure black) and on-stage text inks. */
private val VideoPlayerCanvas = LodyDarkColors.bgBase
private val VideoCanvasPrimaryInk = LodyDarkColors.textPrimary
private val VideoCanvasSecondaryInk = LodyDarkColors.textSecondary
private val CenterPlayButtonSize = 64.dp
private val CenterPlayIconSize = LodyIconSize.xl
private val VideoBufferSpinnerStroke = 2.5.dp
private val VideoSliderThumbSize = 12.dp
private val VideoSliderThumbDragSize = 15.dp
private val VideoBottomBarMaxWidth = 560.dp
private val VideoSpeedMenuWidth = 88.dp
private val VideoSpeedMenuItemHeight = 36.dp
private val VideoSpeedMenuCompactItemHeight = 28.dp
private val VideoSpeedMenuMinMaxHeight = 120.dp
private val VideoCompactViewportHeight = 480.dp
private val VideoSpeedMenuVerticalOffset = LodySpacing.sm + LodySize.controlSm + LodySpacing.xs + LodySpacing.xs

@kotlin.OptIn(ExperimentalCoilApi::class)
@OptIn(UnstableApi::class)
@Composable
internal fun SessionVideoPlayer(
    target: VideoPlayerTarget,
    opener: SessionFileOpener?,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Inherit the active app LodyTheme so floating glass controls, bottom bar, and menus keep
        // frosted translucent white glass in light mode (matching ChatHeader) and dark glass in dark mode.
        val backdrop = rememberLodyBackdrop(VideoPlayerCanvas)
        CompositionLocalProvider(
            LocalLodyBackdrop provides backdrop,
            LocalLodyGlassPage provides VideoPlayerCanvas,
        ) {
            val view = LocalView.current
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            val isNight = LodyTheme.colors.bgBase.luminance() < 0.5f
            SideEffect {
                dialogWindow?.let { window ->
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !isNight
                        isAppearanceLightNavigationBars = false
                    }
                }
            }

            val context = LocalContext.current
            val imageLoader = lodyImageLoader()
            val coroutines = rememberCoroutineScope()
            val cleanupScope = remember(opener) {
                opener?.coroutines ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            }
            val directory = remember(target) {
                if (target is VideoPlayerTarget.Remote) SessionFiles.directory(context) else null
            }
            val resources = remember(directory, cleanupScope) {
                directory?.let { AttachmentSheetResources(it, cleanupScope) }
            }
            val playerState = remember(context) { SessionVideoPlayerState(context) }
            var activeSnapshot by remember(target) { mutableStateOf<DiskCache.Snapshot?>(null) }

            // Release ExoPlayer synchronously on the main thread before closing any DiskCache snapshot
            // or deleting any ephemeral temporary directory.
            DisposableEffect(playerState, resources) {
                onDispose {
                    playerState.release()
                    activeSnapshot?.let { snap ->
                        runCatching { snap.close() }
                        activeSnapshot = null
                    }
                    resources?.dispose()
                }
            }

            // Pause on background; do not auto-resume on foreground return.
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, playerState) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) {
                        playerState.player.pause()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val remoteRef = (target as? VideoPlayerTarget.Remote)?.ref
            val download = rememberAutoRefresh<ResolvedRemoteVideo, SessionFileError>(
                target,
                enabled = remoteRef != null && opener != null,
                policy = ReadBackoffPolicy.Media,
                onError = { error ->
                    val fileError = (error as? SessionFileFailure)?.error ?: SessionFileError.Download
                    val retryable = remoteRef?.downloadable == true && error.isRetryableRead()
                    AutoRefreshOutcome.Failed(fileError, retryable = retryable)
                },
            ) {
                val ref = remoteRef ?: return@rememberAutoRefresh AutoRefreshOutcome.Failed(
                    SessionFileError.Invalid,
                    retryable = false,
                )
                val dir = directory ?: return@rememberAutoRefresh AutoRefreshOutcome.Failed(
                    SessionFileError.Invalid,
                    retryable = false,
                )
                val downloaded = opener!!.downloadVideo(ref, dir)
                AutoRefreshOutcome.Ready(downloaded)
            }

            val readyResolved: ResolvedRemoteVideo? = when (target) {
                is VideoPlayerTarget.Remote -> (download.state as? AutoRefreshState.Ready)?.value
                is VideoPlayerTarget.Local -> null
            }
            LaunchedEffect(readyResolved) {
                val nextSnap = (readyResolved as? ResolvedRemoteVideo.Cached)?.snapshot
                val prev = activeSnapshot
                if (prev != null && prev !== nextSnap) {
                    runCatching { prev.close() }
                }
                activeSnapshot = nextSnap

                val e2eeEphemeral = readyResolved as? ResolvedRemoteVideo.Ephemeral
                val e2eeCoverKey = e2eeEphemeral?.e2eeCoverKey
                if (e2eeCoverKey != null) {
                    withContext(Dispatchers.IO) {
                        val fileUri = Uri.fromFile(e2eeEphemeral.file)
                        val coverRequest = ImageRequest.Builder(context.applicationContext)
                            .data(LocalVideoCoverRequest(fileUri))
                            .memoryCacheKey(e2eeCoverKey)
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .build()
                        val result = try {
                            imageLoader.execute(coverRequest)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            null
                        }
                        if (result is coil3.request.SuccessResult) {
                            LocalVideoDurationCache.get(fileUri.toString())?.let { durationMs ->
                                LocalVideoDurationCache.put(e2eeCoverKey, durationMs)
                            }
                            SessionVideoCache.markReady(e2eeCoverKey)
                        }
                    }
                }
            }
            val readyFile: File? = readyResolved?.file
            val mediaUri: Uri? = when (target) {
                is VideoPlayerTarget.Remote -> readyFile?.let { Uri.fromFile(it) }
                is VideoPlayerTarget.Local -> target.uri
            }

            LaunchedEffect(mediaUri, target.mimeType) {
                mediaUri?.let { playerState.setSource(it, target.mimeType) }
            }

            val phase = resolveVideoPlayerScreenPhase(
                isLocal = target.isLocal,
                downloadState = if (target is VideoPlayerTarget.Remote) download.state else null,
                hasPlaybackError = playerState.playbackError != null,
            )

            val saveLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument(target.mimeType),
            ) { uri ->
                val resolved = readyResolved ?: return@rememberLauncherForActivityResult
                val res = resources ?: return@rememberLauncherForActivityResult
                if (uri == null) return@rememberLauncherForActivityResult
                res.launchSave {
                    val saved = withContext(Dispatchers.IO) {
                        when (resolved) {
                            is ResolvedRemoteVideo.Cached -> {
                                SessionVideoCache.openSnapshot(context, resolved.cacheKey)?.use { snap ->
                                    runCatching {
                                        context.contentResolver.openOutputStream(uri)?.use { output ->
                                            snap.data.toFile().inputStream().use { it.copyTo(output) }
                                        } != null
                                    }.getOrDefault(false)
                                } ?: false
                            }
                            is ResolvedRemoteVideo.Ephemeral -> {
                                runCatching {
                                    context.contentResolver.openOutputStream(uri)?.use { output ->
                                        resolved.file.inputStream().use { it.copyTo(output) }
                                    } != null
                                }.getOrDefault(false)
                            }
                        }
                    }
                    Toast.makeText(
                        context,
                        if (saved) R.string.chat_file_saved else R.string.chat_file_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }

            fun shareVideo() {
                when (target) {
                    is VideoPlayerTarget.Remote -> {
                        when (val resolved = readyResolved ?: return) {
                            is ResolvedRemoteVideo.Cached -> {
                                copyCachedVideoToSessionFilesAndLaunch(
                                    context = context,
                                    scope = coroutines,
                                    cacheKey = resolved.cacheKey,
                                    fileName = target.fileName,
                                    mimeType = target.mimeType,
                                    share = true,
                                )
                            }
                            is ResolvedRemoteVideo.Ephemeral -> {
                                resources?.markShared()
                                SessionFiles.share(context, resolved.file, target.mimeType)
                            }
                        }
                    }
                    is VideoPlayerTarget.Local -> {
                        shareLocalVideo(
                            context = context,
                            scope = coroutines,
                            uri = target.uri,
                            fileName = target.fileName,
                            mimeType = target.mimeType,
                        )
                    }
                }
            }

            fun openExternally() {
                when (target) {
                    is VideoPlayerTarget.Remote -> {
                        when (val resolved = readyResolved ?: return) {
                            is ResolvedRemoteVideo.Cached -> {
                                copyCachedVideoToSessionFilesAndLaunch(
                                    context = context,
                                    scope = coroutines,
                                    cacheKey = resolved.cacheKey,
                                    fileName = target.fileName,
                                    mimeType = target.mimeType,
                                    share = false,
                                )
                            }
                            is ResolvedRemoteVideo.Ephemeral -> {
                                resources?.markShared()
                                val uri = SessionFiles.uri(context, resolved.file)
                                launchExternalVideoView(context, uri, target.mimeType, resolved.file.name)
                            }
                        }
                    }
                    is VideoPlayerTarget.Local -> {
                        openLocalVideoExternally(
                            context = context,
                            scope = coroutines,
                            uri = target.uri,
                            fileName = target.fileName,
                            mimeType = target.mimeType,
                        )
                    }
                }
            }

            when (phase) {
                VideoPlayerScreenPhase.Downloading -> VideoDownloadingScreen(
                    fileName = target.fileName,
                    onDismiss = onDismiss,
                )
                VideoPlayerScreenPhase.RetryableDownloadError,
                VideoPlayerScreenPhase.PermanentError -> {
                    val failed = download.state as? AutoRefreshState.Failed
                    val error = failed?.error ?: SessionFileError.Download
                    VideoDownloadErrorScreen(
                        fileName = target.fileName,
                        errorMessage = stringResource(error.message),
                        retryable = phase == VideoPlayerScreenPhase.RetryableDownloadError,
                        onRetry = { download.refresh() },
                        onDismiss = onDismiss,
                    )
                }
                VideoPlayerScreenPhase.PlaybackFailed -> VideoPlaybackFailedScreen(
                    target = target,
                    hasRemoteFile = readyFile != null,
                    onOpenExternal = ::openExternally,
                    onSave = { saveLauncher.launch(SessionFiles.safeName(target.fileName)) },
                    onShare = ::shareVideo,
                    onDismiss = onDismiss,
                )
                VideoPlayerScreenPhase.Ready -> VideoPlaybackContent(
                    target = target,
                    playerState = playerState,
                    backdrop = backdrop,
                    hasRemoteFile = readyFile != null,
                    onSave = { saveLauncher.launch(SessionFiles.safeName(target.fileName)) },
                    onShare = ::shareVideo,
                    onOpenExternal = ::openExternally,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun VideoDownloadingScreen(
    fileName: String,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(VideoPlayerCanvas),
    ) {
        VideoTopBar(
            fileName = "",
            showSave = false,
            showShare = false,
            remoteActionsEnabled = false,
            showMoreMenu = false,
            onDismiss = onDismiss,
            onSave = {},
            onShare = {},
            onOpenExternal = {},
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = LodySpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                LodyLoadingIndicator(Modifier.size(LodySize.controlLg), color = VideoCanvasPrimaryInk)
                Text(
                    text = fileName,
                    style = LodyTheme.typography.headline,
                    color = VideoCanvasPrimaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                Text(
                    text = stringResource(R.string.chat_video_downloading),
                    style = LodyTheme.typography.subhead,
                    color = VideoCanvasSecondaryInk,
                )
            }
        }
    }
}

@Composable
private fun VideoDownloadErrorScreen(
    fileName: String,
    errorMessage: String,
    retryable: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(VideoPlayerCanvas),
    ) {
        VideoTopBar(
            fileName = fileName,
            showSave = false,
            showShare = false,
            remoteActionsEnabled = false,
            showMoreMenu = false,
            onDismiss = onDismiss,
            onSave = {},
            onShare = {},
            onOpenExternal = {},
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = LodySpacing.xl)
                    .widthIn(max = 300.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(
                    text = errorMessage,
                    style = LodyTheme.typography.subhead,
                    color = VideoCanvasSecondaryInk,
                    textAlign = TextAlign.Center,
                )
                if (retryable) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.chat_retry),
                        onClick = onRetry,
                        emphasized = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.message_close),
                    onClick = onDismiss,
                    emphasized = !retryable,
                    modifier = if (retryable) Modifier.fillMaxWidth() else Modifier,
                )
            }
        }
    }
}

@Composable
private fun VideoPlaybackFailedScreen(
    target: VideoPlayerTarget,
    hasRemoteFile: Boolean,
    onOpenExternal: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canAct = target.isLocal || hasRemoteFile
    Column(
        Modifier
            .fillMaxSize()
            .background(VideoPlayerCanvas),
    ) {
        VideoTopBar(
            fileName = target.fileName,
            showSave = false,
            showShare = false,
            remoteActionsEnabled = false,
            showMoreMenu = false,
            onDismiss = onDismiss,
            onSave = onSave,
            onShare = onShare,
            onOpenExternal = onOpenExternal,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = LodySpacing.xl)
                    .widthIn(max = 300.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(
                    text = stringResource(R.string.chat_video_playback_failed),
                    style = LodyTheme.typography.headline,
                    color = VideoCanvasPrimaryInk,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.chat_video_unsupported_format),
                    style = LodyTheme.typography.subhead,
                    color = VideoCanvasSecondaryInk,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(LodySpacing.xs))
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.chat_video_open_external),
                    onClick = onOpenExternal,
                    enabled = canAct,
                    emphasized = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!target.isLocal) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.chat_file_save),
                        onClick = onSave,
                        enabled = hasRemoteFile,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.chat_file_share),
                    onClick = onShare,
                    enabled = canAct,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlaybackContent(
    target: VideoPlayerTarget,
    playerState: SessionVideoPlayerState,
    backdrop: LodyBackdrop?,
    hasRemoteFile: Boolean,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val colors = LodyTheme.colors
    val coroutines = rememberCoroutineScope()
    var chrome by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var speedMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    val dragY = remember { Animatable(0f) }
    val view = LocalView.current
    val dialogWindow = (view.parent as? DialogWindowProvider)?.window

    // Sync system status bar visibility with chrome so white status bar icons don't blend into bright videos.
    LaunchedEffect(dialogWindow, chrome) {
        dialogWindow?.let { window ->
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (chrome) controller.show(WindowInsetsCompat.Type.statusBars())
            else controller.hide(WindowInsetsCompat.Type.statusBars())
        }
    }
    DisposableEffect(dialogWindow) {
        onDispose {
            dialogWindow?.let { window ->
                WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    // Always reveal chrome when playback ends.
    LaunchedEffect(playerState.isEnded) {
        if (playerState.isEnded) {
            chrome = true
            positionMs = playerState.durationMs
        }
    }

    // Auto-hide chrome after 3s of active playback with no active interaction.
    LaunchedEffect(
        chrome,
        playerState.isPlaying,
        playerState.isBuffering,
        playerState.isEnded,
        isScrubbing,
        speedMenuOpen,
        moreMenuOpen,
    ) {
        if (chrome && playerState.isPlaying && !playerState.isBuffering && !playerState.isEnded &&
            !isScrubbing && !speedMenuOpen && !moreMenuOpen
        ) {
            delay(3000L)
            chrome = false
        }
    }

    // Poll playback position every 500ms while not scrubbing.
    LaunchedEffect(playerState.player, isScrubbing, playerState.isPlaying, playerState.playbackState) {
        if (isScrubbing) return@LaunchedEffect
        while (true) {
            positionMs = playerState.player.currentPosition.coerceAtLeast(0L)
            if (!playerState.isPlaying && !playerState.isBuffering) break
            delay(500L)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heightPx = with(density) { maxHeight.toPx() }
        val compactHeight = maxHeight < VideoCompactViewportHeight
        val speedMenuMaxHeight = if (topBarHeightPx > 0 && bottomBarHeightPx > 0) {
            (maxHeight - with(density) { topBarHeightPx.toDp() } - with(density) { bottomBarHeightPx.toDp() } - LodySpacing.md)
                .coerceAtLeast(VideoSpeedMenuMinMaxHeight)
        } else {
            Dp.Unspecified
        }
        val progress = (dragY.value / (heightPx * 0.5f)).coerceIn(0f, 1f)
        val closeThreshold = with(density) { 100.dp.toPx() }
        val showOverlay = chrome && progress == 0f
        val shouldSyncBackdrop = showOverlay || playerState.isBuffering || moreMenuOpen || speedMenuOpen || isScrubbing

        LaunchedEffect(shouldSyncBackdrop, backdrop) {
            if (shouldSyncBackdrop) backdrop?.invalidate()
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(VideoPlayerCanvas.copy(alpha = 1f - progress)),
        ) {
            // Backdrop source: video canvas (all floating glass sits outside).
            Box(
                Modifier
                    .fillMaxSize()
                    .lodyBackdropSource(backdrop),
            ) {
                // Video canvas layer owns downward-only swipe-to-dismiss; disabled while scrubbing.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = dragY.value
                            val scale = 1f - progress * 0.3f
                            scaleX = scale
                            scaleY = scale
                        }
                        .draggable(
                            state = rememberDraggableState { delta ->
                                coroutines.launch { dragY.snapTo((dragY.value + delta).coerceAtLeast(0f)) }
                            },
                            orientation = Orientation.Vertical,
                            enabled = !isScrubbing,
                            onDragStopped = { velocity ->
                                coroutines.launch {
                                    if (dragY.value > closeThreshold || velocity > 1500f) {
                                        dragY.animateTo(heightPx, tween(180))
                                        onDismiss()
                                    } else {
                                        dragY.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 500f))
                                    }
                                }
                            },
                        ),
                ) {
                    val syncTexture = remember { mutableStateOf<BackdropSyncTextureView?>(null) }
                    AndroidView(
                        factory = { ctx ->
                            val textureView = BackdropSyncTextureView(ctx).also {
                                it.backdrop = backdrop
                                it.syncEnabled = shouldSyncBackdrop
                                syncTexture.value = it
                            }
                            playerState.player.setVideoTextureView(textureView)
                            AspectRatioFrameLayout(ctx).apply {
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                addView(
                                    textureView,
                                    android.view.ViewGroup.LayoutParams(
                                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                    ),
                                )
                            }
                        },
                        update = { frameLayout ->
                            frameLayout.keepScreenOn = playerState.isPlaying
                            if (playerState.videoAspectRatio > 0f) {
                                frameLayout.setAspectRatio(playerState.videoAspectRatio)
                            }
                            syncTexture.value?.let { tv ->
                                tv.backdrop = backdrop
                                tv.syncEnabled = shouldSyncBackdrop
                            }
                        },
                        onRelease = {
                            syncTexture.value?.let { tv ->
                                playerState.player.clearVideoTextureView(tv)
                            }
                            syncTexture.value = null
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Transparent tap layer above TextureView to toggle chrome.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                chrome = !chrome
                            },
                    )
                }
            }

            // Floating glass controls live strictly outside lodyBackdropSource.
            AnimatedVisibility(
                visible = showOverlay || playerState.isEnded || playerState.isBuffering,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center),
            ) {
                if (playerState.isBuffering && !playerState.isPlaying) {
                    Box(
                        modifier = Modifier
                            .size(CenterPlayButtonSize)
                            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(CenterPlayIconSize),
                            color = colors.iconPrimary,
                            trackColor = Color.Transparent,
                            strokeWidth = VideoBufferSpinnerStroke,
                        )
                    }
                } else {
                    val centerActionLabel = stringResource(
                        when {
                            playerState.isEnded -> R.string.chat_video_replay
                            playerState.isPlaying -> R.string.chat_video_pause
                            else -> R.string.chat_video_play
                        },
                    )
                    LodyRoundGlassButton(
                        icon = if (playerState.isPlaying) LodyMenuIcons.PauseFill else LodyMenuIcons.PlayFill,
                        contentDescription = centerActionLabel,
                        onClick = {
                            playerState.togglePlayPause()
                            chrome = true
                        },
                        touchSize = CenterPlayButtonSize,
                        visualSize = CenterPlayButtonSize,
                        iconSize = CenterPlayIconSize,
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                }
            }

            AnimatedVisibility(
                visible = showOverlay,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                VideoTopBar(
                    fileName = target.fileName,
                    showSave = !target.isLocal,
                    showShare = true,
                    remoteActionsEnabled = target.isLocal || hasRemoteFile,
                    showMoreMenu = true,
                    compact = compactHeight,
                    moreMenuExpanded = moreMenuOpen,
                    onMoreMenuExpandedChange = { moreMenuOpen = it },
                    onDismiss = onDismiss,
                    onSave = onSave,
                    onShare = onShare,
                    onOpenExternal = onOpenExternal,
                    modifier = Modifier.onSizeChanged { topBarHeightPx = it.height },
                )
            }

            AnimatedVisibility(
                visible = showOverlay,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                val displayedPosition = if (isScrubbing) scrubPositionMs else positionMs
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { bottomBarHeightPx = it.height }
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    VideoBottomBar(
                        positionMs = displayedPosition,
                        durationMs = playerState.durationMs,
                        isPlaying = playerState.isPlaying,
                        isEnded = playerState.isEnded,
                        muted = playerState.muted,
                        speed = playerState.speed,
                        compactSpeedMenu = compactHeight,
                        speedMenuMaxHeight = speedMenuMaxHeight,
                        speedMenuExpanded = speedMenuOpen,
                        onSpeedMenuExpandedChange = { speedMenuOpen = it },
                        onSelectSpeed = { playerState.setPlaybackSpeed(it) },
                        onScrubStart = { ms ->
                            isScrubbing = true
                            scrubPositionMs = ms
                        },
                        onScrubChange = { ms ->
                            scrubPositionMs = ms
                        },
                        onScrubFinish = {
                            playerState.seekTo(scrubPositionMs)
                            positionMs = scrubPositionMs
                            isScrubbing = false
                        },
                        onTogglePlayPause = { playerState.togglePlayPause() },
                        onToggleMute = { playerState.toggleMute() },
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoTopBar(
    fileName: String,
    showSave: Boolean,
    showShare: Boolean,
    remoteActionsEnabled: Boolean,
    showMoreMenu: Boolean,
    compact: Boolean = false,
    moreMenuExpanded: Boolean = false,
    onMoreMenuExpandedChange: (Boolean) -> Unit = {},
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val videoBackdrop = LocalLodyBackdrop.current
    val colors = LodyTheme.colors
    val verticalPadding = if (compact) LodySpacing.xs else LodySpacing.sm
    CompositionLocalProvider(
        LocalLodyBackdrop provides null,
        LocalLodyGlassPage provides colors.bgBase,
    ) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(colors.bgBase)
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = LodySpacing.md, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            LodyRoundGlassButton(
                icon = LodyMenuIcons.Xmark,
                contentDescription = stringResource(R.string.message_close),
                onClick = onDismiss,
                fillAlpha = LodyOpacity.glassControlFill,
            )
            Text(
                text = fileName,
                style = LodyTheme.typography.headline,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = LodySpacing.xs),
            )
            if (showSave) {
                LodyRoundGlassButton(
                    icon = LodyMenuIcons.ArrowDownToLine,
                    contentDescription = stringResource(R.string.chat_file_save),
                    onClick = onSave,
                    enabled = remoteActionsEnabled,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            if (showShare) {
                LodyRoundGlassButton(
                    icon = LodyMenuIcons.Share,
                    contentDescription = stringResource(R.string.chat_file_share),
                    onClick = onShare,
                    enabled = remoteActionsEnabled,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            if (showMoreMenu) {
                Box {
                    LodyRoundGlassButton(
                        icon = LodyMenuIcons.Ellipsis,
                        contentDescription = stringResource(R.string.machines_more),
                        onClick = { onMoreMenuExpandedChange(true) },
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                    CompositionLocalProvider(
                        LocalLodyBackdrop provides videoBackdrop,
                        LocalLodyGlassPage provides VideoPlayerCanvas,
                    ) {
                        LodyDropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { onMoreMenuExpandedChange(false) },
                            fillAlpha = LodyOpacity.glassMenuFill,
                        ) {
                            LodyDropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_video_open_external)) },
                                onClick = {
                                    onMoreMenuExpandedChange(false)
                                    onOpenExternal()
                                },
                                leadingIcon = {
                                    Icon(
                                        LodyIcons.ExternalLink,
                                        contentDescription = null,
                                        modifier = Modifier.size(LodyIconSize.md),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoBottomBar(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    isEnded: Boolean,
    muted: Boolean,
    speed: Float,
    compactSpeedMenu: Boolean,
    speedMenuMaxHeight: Dp = Dp.Unspecified,
    speedMenuExpanded: Boolean,
    onSpeedMenuExpandedChange: (Boolean) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onScrubStart: (Long) -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubFinish: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val safeDuration = durationMs.coerceAtLeast(1L)
    val sliderFraction = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val playPauseLabel = stringResource(
        when {
            isEnded -> R.string.chat_video_replay
            isPlaying -> R.string.chat_video_pause
            else -> R.string.chat_video_play
        },
    )
    val muteLabel = stringResource(if (muted) R.string.chat_video_unmute else R.string.chat_video_mute)

    Column(
        modifier = modifier
            .widthIn(max = VideoBottomBarMaxWidth)
            .fillMaxWidth()
            .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl), fillAlpha = LodyOpacity.glassMenuFill)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(LodySize.controlSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            VideoCanvasScrubber(
                fraction = sliderFraction,
                durationMs = durationMs,
                onScrubStart = onScrubStart,
                onScrubChange = onScrubChange,
                onScrubFinish = onScrubFinish,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${formatVideoDuration(positionMs, zeroPadMinutes = true)} / ${formatVideoDuration(durationMs, zeroPadMinutes = true)}",
                style = LodyTheme.typography.caption.copy(fontFeatureSettings = "tnum"),
                color = colors.textPrimary.copy(alpha = 0.85f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(LodySize.controlMd)
                    .clip(CircleShape)
                    .background(colors.fillSecondary)
                    .clickable(role = Role.Button, onClickLabel = playPauseLabel, onClick = onTogglePlayPause)
                    .semantics { contentDescription = playPauseLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) LodyMenuIcons.PauseFill else LodyMenuIcons.PlayFill,
                    contentDescription = null,
                    tint = colors.iconPrimary,
                    modifier = Modifier.size(LodyIconSize.md),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Box {
                    Box(
                        modifier = Modifier
                            .height(LodySize.controlSm)
                            .clip(CircleShape)
                            .background(colors.fillSecondary)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.chat_video_speed),
                            ) { onSpeedMenuExpandedChange(true) }
                            .padding(horizontal = LodySpacing.md),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = formatPlaybackSpeed(speed),
                            style = LodyTheme.typography.footnote.copy(fontFeatureSettings = "tnum"),
                            color = colors.textPrimary,
                        )
                    }
                    // Anchor at the pill's trailing edge so GlassMenuPosition right-aligns the
                    // menu and places its bottom edge 8dp above the top of VideoBottomBar.
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(width = 1.dp, height = LodySize.controlSm),
                    ) {
                        LodyDropdownMenu(
                            expanded = speedMenuExpanded,
                            onDismissRequest = { onSpeedMenuExpandedChange(false) },
                            modifier = if (speedMenuMaxHeight != Dp.Unspecified) {
                                Modifier.heightIn(max = speedMenuMaxHeight)
                            } else {
                                Modifier
                            },
                            offset = DpOffset(-VideoSpeedMenuWidth, VideoSpeedMenuVerticalOffset),
                            minWidth = VideoSpeedMenuWidth,
                            fillAlpha = LodyOpacity.glassMenuFill,
                            contentPadding = PaddingValues(vertical = LodySpacing.xs),
                        ) {
                            val itemHeight = if (compactSpeedMenu) {
                                VideoSpeedMenuCompactItemHeight
                            } else {
                                VideoSpeedMenuItemHeight
                            }
                            VideoSpeedOptions.forEach { option ->
                                val selected = option == speed
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(itemHeight)
                                        .clickable(role = Role.Button) {
                                            onSelectSpeed(option)
                                            onSpeedMenuExpandedChange(false)
                                        }
                                        .padding(horizontal = LodySpacing.md),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = formatPlaybackSpeed(option),
                                        style = LodyTheme.typography.footnote.copy(
                                            fontFeatureSettings = "tnum",
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = colors.textPrimary,
                                    )
                                    if (selected) {
                                        Icon(
                                            imageVector = LodyMenuIcons.Checkmark,
                                            contentDescription = null,
                                            tint = colors.iconPrimary,
                                            modifier = Modifier.size(LodyIconSize.sm),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(LodySize.controlMd)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = muteLabel, onClick = onToggleMute)
                        .semantics { contentDescription = muteLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (muted) LodyMenuIcons.SpeakerSlashFill else LodyMenuIcons.Speaker2Fill,
                        contentDescription = null,
                        tint = colors.iconPrimary,
                        modifier = Modifier.size(LodyIconSize.md),
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoCanvasScrubber(
    fraction: Float,
    durationMs: Long,
    onScrubStart: (Long) -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    var dragging by remember { mutableStateOf(false) }
    val thumbSize by animateDpAsState(
        targetValue = if (dragging) VideoSliderThumbDragSize else VideoSliderThumbSize,
        animationSpec = tween(durationMillis = 120),
        label = "videoScrubberThumb",
    )
    val enabled = durationMs > 0L

    Box(
        modifier = modifier
            .height(LodySize.controlSm)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
                if (enabled) {
                    setProgress { targetFraction ->
                        val nextMs = computeScrubberPositionMs(targetFraction, durationMs)
                        onScrubStart(nextMs)
                        onScrubChange(nextMs)
                        onScrubFinish()
                        true
                    }
                }
            }
            .pointerInput(durationMs, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val nextFraction = computeScrubberFraction(offset.x, size.width.toFloat())
                    val nextMs = computeScrubberPositionMs(nextFraction, durationMs)
                    onScrubStart(nextMs)
                    onScrubChange(nextMs)
                    onScrubFinish()
                }
            }
            .pointerInput(durationMs, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        val nextFraction = computeScrubberFraction(offset.x, size.width.toFloat())
                        onScrubStart(computeScrubberPositionMs(nextFraction, durationMs))
                    },
                    onDragEnd = {
                        dragging = false
                        onScrubFinish()
                    },
                    onDragCancel = {
                        dragging = false
                        onScrubFinish()
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val nextFraction = computeScrubberFraction(change.position.x, size.width.toFloat())
                        onScrubChange(computeScrubberPositionMs(nextFraction, durationMs))
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val trackHeight = LodySize.progress.toPx()
            val centerY = size.height / 2f
            val trackTop = centerY - trackHeight / 2f
            val radius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
            drawRoundRect(
                color = colors.textPrimary.copy(alpha = 0.18f),
                topLeft = Offset(0f, trackTop),
                size = Size(size.width, trackHeight),
                cornerRadius = radius,
            )
            val clamped = fraction.coerceIn(0f, 1f)
            val activeWidth = (size.width * clamped).coerceIn(0f, size.width)
            if (activeWidth > 0f) {
                drawRoundRect(
                    color = colors.textPrimary,
                    topLeft = Offset(0f, trackTop),
                    size = Size(activeWidth, trackHeight),
                    cornerRadius = radius,
                )
            }
            val thumbRadius = thumbSize.toPx() / 2f
            val thumbX = (size.width * clamped).coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
            drawCircle(
                color = colors.textPrimary,
                radius = thumbRadius,
                center = Offset(thumbX, centerY),
            )
        }
    }
}

private fun launchExternalVideoView(context: Context, uri: Uri, mimeType: String, name: String) {
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    view.clipData = ClipData.newRawUri(name, uri)
    try {
        context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.chat_file_no_app, Toast.LENGTH_SHORT).show()
    }
}

private fun launchShareUri(context: Context, uri: Uri, mimeType: String, name: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    context.startActivity(Intent.createChooser(send, null))
}

private fun shareLocalVideo(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    fileName: String,
    mimeType: String,
) {
    when (resolveLocalShareRoute(uri.scheme)) {
        LocalShareRoute.CopyToSessionFiles -> copyLocalFileToSessionFilesAndLaunch(
            context = context,
            scope = scope,
            sourceUri = uri,
            fileName = fileName,
            mimeType = mimeType,
            share = true,
        )
        LocalShareRoute.DirectContentUri -> try {
            launchShareUri(context, uri, mimeType, fileName)
        } catch (_: SecurityException) {
            copyLocalFileToSessionFilesAndLaunch(
                context = context,
                scope = scope,
                sourceUri = uri,
                fileName = fileName,
                mimeType = mimeType,
                share = true,
            )
        }
    }
}

private fun openLocalVideoExternally(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    fileName: String,
    mimeType: String,
) {
    if (uri.scheme == "file") {
        copyLocalFileToSessionFilesAndLaunch(
            context = context,
            scope = scope,
            sourceUri = uri,
            fileName = fileName,
            mimeType = mimeType,
            share = false,
        )
    } else {
        try {
            launchExternalVideoView(context, uri, mimeType, fileName)
        } catch (_: SecurityException) {
            copyLocalFileToSessionFilesAndLaunch(
                context = context,
                scope = scope,
                sourceUri = uri,
                fileName = fileName,
                mimeType = mimeType,
                share = false,
            )
        }
    }
}

@kotlin.OptIn(ExperimentalCoilApi::class)
private fun copyCachedVideoToSessionFilesAndLaunch(
    context: Context,
    scope: CoroutineScope,
    cacheKey: String,
    fileName: String,
    mimeType: String,
    share: Boolean,
) {
    scope.launch {
        val copied = withContext(Dispatchers.IO) {
            SessionVideoCache.openSnapshot(context, cacheKey)?.use { snap ->
                runCatching {
                    val dir = SessionFiles.directory(context).apply { mkdirs() }
                    val target = File(dir, SessionFiles.safeName(fileName))
                    snap.data.toFile().inputStream().use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (target.length() > 0L) target else {
                        target.delete()
                        null
                    }
                }.getOrNull()
            }
        }
        if (copied == null) {
            Toast.makeText(context, R.string.chat_file_error_unavailable, Toast.LENGTH_SHORT).show()
        } else if (share) {
            SessionFiles.share(context, copied, mimeType)
        } else {
            launchExternalVideoView(context, SessionFiles.uri(context, copied), mimeType, copied.name)
        }
    }
}

private fun copyLocalFileToSessionFilesAndLaunch(
    context: Context,
    scope: CoroutineScope,
    sourceUri: Uri,
    fileName: String,
    mimeType: String,
    share: Boolean,
) {
    scope.launch {
        val copied = withContext(Dispatchers.IO) {
            runCatching {
                val dir = SessionFiles.directory(context).apply { mkdirs() }
                val target = File(dir, SessionFiles.safeName(fileName))
                var total = 0L
                val ok = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > SessionAttachmentUploads.FILE_LIMIT) return@use false
                            output.write(buffer, 0, read)
                        }
                        true
                    }
                } ?: false
                if (ok && total > 0L) target else {
                    target.delete()
                    null
                }
            }.getOrNull()
        }
        if (copied == null) {
            Toast.makeText(context, R.string.chat_file_error_unavailable, Toast.LENGTH_SHORT).show()
        } else if (share) {
            SessionFiles.share(context, copied, mimeType)
        } else {
            launchExternalVideoView(context, SessionFiles.uri(context, copied), mimeType, copied.name)
        }
    }
}
