package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitViewController
import androidx.compose.ui.unit.Dp
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.video_playback_failed
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import kotlin.time.TimeSource
import org.jetbrains.compose.resources.stringResource
import org.lighthousegames.logging.logging
import com.udnahc.immichgallery.domain.model.SlideshowMediaRequest
import platform.AVFoundation.*
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.currentItem
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVKit.AVPlayerViewController
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIScreen
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UITapGestureRecognizer
import platform.UIKit.UIWindowScene
import platform.darwin.NSObject
import kotlinx.cinterop.ObjCAction

private val log = logging()

private enum class IosVideoSource {
    ORIGINAL,
    PLAYBACK,
}

// NSObject subclass so the surface UITapGestureRecognizer has a valid
// target/action pair. Native playback controls are disabled; the shared Compose
// controls are a sibling drawn above the interop view, so their touches are
// handled by Compose and never reach this recognizer.
@OptIn(BetaInteropApi::class)
private class VideoTapHandler(var onTap: () -> Unit) : NSObject() {
    @ObjCAction
    fun handleTap() {
        onTap()
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun PlatformVideoPlayer(
    playbackUrl: String,
    originalUrl: String,
    apiKey: String,
    isCurrentPage: Boolean,
    onTap: () -> Unit,
    modifier: Modifier,
    bottomChromePadding: Dp,
    normalControlsVisible: Boolean,
    onNormalControlsInteraction: () -> Unit,
    onNormalControlsHoldChange: (ViewerChromeHold, Boolean) -> Unit,
    slideshowRequest: SlideshowMediaRequest?,
    muted: Boolean,
    onSlideshowEvent: (SlideshowMediaRequest, SlideshowMediaEvent) -> Unit
) {
    // On iOS, try the authenticated original file first. AVPlayer natively decodes
    // mp4/m4v/mov/hevc containers, so the /original endpoint works for the
    // vast majority of user videos. Immich's /video/playback transcode has
    // been observed to produce streams where the audio track decodes but the
    // video track doesn't (black screen + advancing seekbar). Falling back
    // to the transcode covers formats AVPlayer can't open natively (webm, mkv).
    val authenticatedOriginal = remember(originalUrl, apiKey) {
        AuthenticatedMediaUrl.create(originalUrl, apiKey)?.let { NSURL.URLWithString(it.url) }
    }
    val authenticatedPlayback = remember(playbackUrl, apiKey) {
        AuthenticatedMediaUrl.create(playbackUrl, apiKey)?.let { NSURL.URLWithString(it.url) }
    }
    // Outlives source fallback so manual pause/mute survive the player swap.
    val normalState = rememberNormalVideoPlaybackState(originalUrl, playbackUrl, apiKey)
    val attempt = normalState.retryAttempt
    var currentSource by remember(originalUrl, playbackUrl, apiKey, slideshowRequest, attempt) {
        mutableStateOf(
            if (authenticatedOriginal != null) {
                IosVideoSource.ORIGINAL
            } else {
                IosVideoSource.PLAYBACK
            }
        )
    }
    val currentMediaUrl = when (currentSource) {
        IosVideoSource.ORIGINAL -> authenticatedOriginal
        IosVideoSource.PLAYBACK -> authenticatedPlayback
    }
    if (currentMediaUrl == null) {
        LaunchedEffect(slideshowRequest, attempt) {
            if (slideshowRequest != null) onSlideshowEvent(slideshowRequest, SlideshowMediaEvent.Failed)
            else normalState.failed(attempt)
        }
        if (slideshowRequest == null) {
            VideoUnavailableSurface(
                normalState = null,
                isCurrentPage = isCurrentPage,
                onTap = onTap,
                onInteraction = onNormalControlsInteraction,
                modifier = modifier,
                message = stringResource(Res.string.video_playback_failed)
            )
        }
        return
    }

    log.d { "PlatformVideoPlayer(iOS): loading <redacted>" }

    val player = remember(currentMediaUrl, currentSource, slideshowRequest, attempt) {
        val asset = AVURLAsset(uRL = currentMediaUrl, options = null)
        AVPlayer(playerItem = AVPlayerItem(asset = asset))
    }

    LaunchedEffect(player, slideshowRequest) {
        if (slideshowRequest == null) normalState.opening(attempt)
    }
    var ended by remember(player) { mutableStateOf(false) }
    val normalWatchdog = remember(player, authenticatedPlayback) {
        NormalVideoWatchdog(canFallback = currentSource == IosVideoSource.ORIGINAL && authenticatedPlayback != null)
    }
    fun seek(seconds: Double) {
        val token = normalWatchdog.beginSeek()
        player.seekToTime(CMTimeMakeWithSeconds(seconds, VIDEO_SEEK_TIMESCALE)) { _ ->
            NSOperationQueue.mainQueue.addOperationWithBlock { normalWatchdog.finishSeek(token) }
        }
    }

    val showControls by rememberUpdatedState(normalControlsVisible)
    LaunchedEffect(isCurrentPage, player, currentSource, authenticatedPlayback) {
        if (slideshowRequest != null || !isCurrentPage) return@LaunchedEffect
        normalWatchdog.resetProgress()
        var lastObservation = TimeSource.Monotonic.markNow()
        while (normalState.retryAttempt == attempt && normalState.loadStatus != NormalVideoLoadStatus.Failed) {
            val item = player.currentItem()
            val ready = item?.status == AVPlayerItemStatusReadyToPlay
            val seconds = if (ready) CMTimeGetSeconds(player.currentTime()) else null
            val position = seconds?.let { if (it.isFinite() && it > 0) (it * 1_000).toLong() else 0L }
            val elapsed = lastObservation.elapsedNow().inWholeMilliseconds
            lastObservation = TimeSource.Monotonic.markNow()
            // The error log survives re-entry and can contain recovered errors. Only a terminal
            // status or absence of actual progress warrants abandoning the current source.
            val decision = normalWatchdog.observe(
                elapsedMillis = elapsed,
                positionMillis = position,
                failed = item?.status == AVPlayerItemStatusFailed,
                paused = normalState.userPaused && normalState.loadStatus == NormalVideoLoadStatus.Ready,
                ended = ended
            )
            when (decision) {
                SlideshowVideoFallbackDecision.FALLBACK -> {
                    currentSource = IosVideoSource.PLAYBACK
                    return@LaunchedEffect
                }
                SlideshowVideoFallbackDecision.FAILED -> {
                    normalState.failed(attempt)
                    return@LaunchedEffect
                }
                SlideshowVideoFallbackDecision.WAIT -> Unit
            }
            if (ready) {
                normalState.ready(attempt)
                if (showControls) {
                    normalState.positionSeconds = seconds?.toFloat() ?: 0f
                    normalState.durationSeconds = item?.let { CMTimeGetSeconds(it.duration).toFloat() } ?: 0f
                }
            }
            delay(FAILURE_OBSERVATION_INTERVAL_MILLIS)
        }
    }

    // Keyed on player so a source-fallback replacement inherits mute and the chosen volume.
    LaunchedEffect(player, muted, normalState.muted, normalState.volume) {
        player.muted = if (slideshowRequest != null) muted else normalState.muted
        if (slideshowRequest == null) player.volume = normalState.volume
    }
    // Lifecycle eligibility never rewrites the user's pause intent. Normal video plays at the
    // selected rate only while active and user-playing, so a speed change cannot start a paused
    // player; slideshow keeps its normal rate.
    LaunchedEffect(isCurrentPage, player, normalState.userPaused, normalState.speed, normalState.loadStatus) {
        if (isCurrentPage && (slideshowRequest != null ||
                (!normalState.userPaused && normalState.loadStatus != NormalVideoLoadStatus.Failed))) {
            log.d { "PlatformVideoPlayer(iOS): playing" }
            // Apply saved mute before any play/rate command, including fallback and resume.
            player.muted = if (slideshowRequest != null) muted else normalState.muted
            if (slideshowRequest != null) {
                player.play()
            } else {
                player.rate = normalState.speed.rate
            }
        } else {
            log.d { "PlatformVideoPlayer(iOS): pausing" }
            player.pause()
        }
    }
    val ownsBrightness = slideshowRequest == null && isCurrentPage
    // Only the current normal player overrides screen brightness; leaving eligibility restores it,
    // and regaining it reapplies the user's level after capturing a fresh pre-override value.
    DisposableEffect(normalState, ownsBrightness) {
        if (!ownsBrightness) return@DisposableEffect onDispose {}
        VideoScreenBrightness.begin(normalState, activeScreen())
        normalState.brightness?.let { VideoScreenBrightness.apply(normalState, it) }
        onDispose { VideoScreenBrightness.end(normalState) }
    }

    val latestPlaying by rememberUpdatedState(isCurrentPage)
    val latestSlideshowEvent by rememberUpdatedState(onSlideshowEvent)
    val fallbackPolicy = remember(slideshowRequest) { SlideshowVideoFallbackPolicy() }
    DisposableEffect(player, slideshowRequest) {
        val captured = slideshowRequest
        val capturedSource = currentSource
        val item = player.currentItem()
        var installed = true
        val center = NSNotificationCenter.defaultCenter
        val observer = if (item != null) center.addObserverForName(
            AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue
        ) {
            if (installed && normalState.retryAttempt == attempt &&
                currentSource == capturedSource && player.currentItem() == item) {
                ended = true
                // Normal video stops at its end; show Play so the next press replays from the start.
                if (captured != null) latestSlideshowEvent(captured, SlideshowMediaEvent.Completed)
                else normalState.userPaused = true
            }
        } else null
        onDispose { installed = false; observer?.let(center::removeObserver) }
    }
    LaunchedEffect(player, slideshowRequest, currentSource) {
        val captured = slideshowRequest ?: return@LaunchedEffect
        var previousPosition = 0L
        while (true) {
            delay(FAILURE_OBSERVATION_INTERVAL_MILLIS)
            if (!latestPlaying || ended) continue
            val item = player.currentItem() ?: continue
            val seconds = CMTimeGetSeconds(player.currentTime())
            val position = if (seconds.isFinite() && seconds > 0) (seconds * 1_000).toLong() else 0L
            val advancing = item.status == AVPlayerItemStatusReadyToPlay && position > previousPosition
            // Error logs include recovered historical failures; progress/stall is authoritative.
            val failed = item.status == AVPlayerItemStatusFailed
            when (fallbackPolicy.observe(FAILURE_OBSERVATION_INTERVAL_MILLIS, advancing, failed,
                canFallback = currentSource == IosVideoSource.ORIGINAL && authenticatedPlayback != null)) {
                SlideshowVideoFallbackDecision.FALLBACK -> {
                    latestSlideshowEvent(captured, SlideshowMediaEvent.Fallback)
                    currentSource = IosVideoSource.PLAYBACK
                    return@LaunchedEffect
                }
                SlideshowVideoFallbackDecision.FAILED -> {
                    latestSlideshowEvent(captured, SlideshowMediaEvent.Failed)
                    return@LaunchedEffect
                }
                SlideshowVideoFallbackDecision.WAIT -> Unit
            }
            latestSlideshowEvent(captured, SlideshowMediaEvent.Buffering(
                player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate))
            if (advancing) {
                previousPosition = position
                latestSlideshowEvent(captured, SlideshowMediaEvent.Progress(position))
            }
        }
    }

    DisposableEffect(player) {
        onDispose {
            log.d { "PlatformVideoPlayer(iOS): disposing player" }
            player.pause()
            player.replaceCurrentItemWithPlayerItem(null)
        }
    }

    // Capture the latest onTap through a wrapper so the gesture handler
    // (installed once in factory) always calls the current callback.
    val latestOnTap by rememberUpdatedState(onTap)
    val tapHandler = remember { VideoTapHandler { latestOnTap() } }

    Box(modifier = modifier) {
        // Side-drag gestures sit on the Box wrapping the interop view; native touch delivery
        // under cooperative interop needs device verification.
        NormalVideoGestureSurface(
            enabled = slideshowRequest == null && isCurrentPage,
            brightnessLevel = { normalState.brightness ?: VideoScreenBrightness.currentLevel(activeScreen()) },
            volumeLevel = { normalState.effectiveVolume },
            onBrightnessChange = { level ->
                normalState.brightness = level
                VideoScreenBrightness.apply(normalState, level)
            },
            onVolumeChange = { level ->
                normalState.adjustVolume(level, unmute = { normalState.muted = false }, setVolume = {})
            },
            onHoldChange = onNormalControlsHoldChange,
            modifier = Modifier.fillMaxSize()
        ) {
            UIKitViewController(
                factory = {
                    AVPlayerViewController().apply {
                        this.player = player
                        this.showsPlaybackControls = false
                        this.allowsPictureInPicturePlayback = false
                        this.videoGravity = AVLayerVideoGravityResizeAspect
                        val tap = UITapGestureRecognizer(
                            target = tapHandler,
                            action = NSSelectorFromString("handleTap")
                        )
                        tap.cancelsTouchesInView = false
                        view.addGestureRecognizer(tap)
                    }
                },
                update = { vc ->
                    vc.showsPlaybackControls = false
                    if (vc.player !== player) {
                        vc.player = player
                    }
                },
                onRelease = { vc -> vc.player = null },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (slideshowRequest == null) {
            NormalVideoRecovery(
                state = normalState,
                visible = isCurrentPage,
                onInteraction = onNormalControlsInteraction,
                modifier = Modifier.align(Alignment.Center)
            )
            NormalVideoControls(
                state = normalState,
                visible = normalControlsVisible,
                onPlayPause = {
                    if (normalState.userPaused && ended) {
                        seek(0.0)
                        ended = false
                    }
                    normalState.userPaused = !normalState.userPaused
                },
                onMuteToggle = { normalState.muted = !normalState.muted },
                onSeek = { seconds ->
                    // A seek that lands at a known end keeps the replay marker so the next Play
                    // rewinds; any earlier target clears it. Pause intent is left unchanged.
                    val duration = validVideoDuration(normalState.durationSeconds)
                    val target = if (duration != null) seconds.coerceIn(0f, duration) else seconds.coerceAtLeast(0f)
                    ended = duration != null && target >= duration
                    normalState.positionSeconds = target
                    seek(target.toDouble())
                },
                onInteraction = onNormalControlsInteraction,
                onHoldChange = onNormalControlsHoldChange,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromePadding)
            )
        }
    }
}

// Prefer the foreground scene's screen; fall back to the main screen.
private fun activeScreen(): UIScreen =
    UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
        ?.screen
        ?: UIScreen.mainScreen

/**
 * One screen-brightness override at a time, owned by the current normal player's state. A newly
 * active owner takes over the original pre-override value, so a late disposal from the previous
 * page cannot restore over it, and only the owner that applied a level restores it.
 */
private object VideoScreenBrightness {
    private var owner: Any? = null
    private var screen: UIScreen? = null
    private var prior = 1.0
    private var overridden = false

    fun currentLevel(target: UIScreen): Float = target.brightness.toFloat().coerceIn(0f, 1f)

    fun begin(token: Any, target: UIScreen) {
        val current = screen
        if (owner != null && current != null) {
            if (overridden) current.brightness = prior
            if (current !== target) prior = target.brightness
        } else {
            prior = target.brightness
        }
        owner = token
        screen = target
        overridden = false
    }

    fun apply(token: Any, level: Float) {
        val target = screen ?: return
        if (owner !== token) return
        target.brightness = level.coerceIn(0f, 1f).toDouble()
        overridden = true
    }

    fun end(token: Any) {
        if (owner !== token) return
        if (overridden) screen?.brightness = prior
        owner = null
        screen = null
        overridden = false
    }
}

private const val VIDEO_SEEK_TIMESCALE = 600

private const val FAILURE_OBSERVATION_INTERVAL_MILLIS = 100L
