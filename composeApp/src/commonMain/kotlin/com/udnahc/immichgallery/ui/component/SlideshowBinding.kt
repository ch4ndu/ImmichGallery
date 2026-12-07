package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import com.udnahc.immichgallery.AppLifecycle
import com.udnahc.immichgallery.domain.model.*
import com.udnahc.immichgallery.ui.util.rememberScreenWakeLock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.TimeSource
import org.koin.compose.viewmodel.koinViewModel

/** One consumer owns decisions; source snapshots conflate and ticks never queue. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SlideshowBinding(
    requestBucket: (String, Boolean) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    nowMillis: (() -> Long)? = null,
    private val automaticTicks: Boolean = true
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val commands = Channel<(SlideshowPlaybackController) -> Unit>(64)
    private val environments = Channel<Boolean>(Channel.CONFLATED)
    private val progressEvents = Channel<Pair<SlideshowMediaRequest, SlideshowMediaEvent.Progress>>(Channel.CONFLATED)
    private val sources = Channel<() -> List<SlideshowSourceItem>>(Channel.CONFLATED)
    private val origin = TimeSource.Monotonic.markNow()
    private val controller = SlideshowPlaybackController(nowMillis ?: { origin.elapsedNow().inWholeMilliseconds }, requestBucket)
    val state: StateFlow<SlideshowPlaybackState> = controller.state
    val uiState = state.map { it.copy(motionProgress = 0f) }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, SlideshowPlaybackState())

    init {
        scope.launch {
            try {
                while (isActive) {
                    select<Unit> {
                        environments.onReceive { controller.setEnvironment(it) }
                        sources.onReceive { controller.updateSource(it) }
                        progressEvents.onReceive { (request, event) -> controller.mediaEvent(request, event) }
                        commands.onReceive { command ->
                            sources.tryReceive().getOrNull()?.let(controller::updateSource)
                            command(controller)
                        }
                        if (automaticTicks && controller.state.value.config != null) onTimeout(33) { }
                    }
                    if (controller.state.value.config != null) {
                        controller.tick()
                    }
                }
            } finally { controller.close() }
        }
    }

    fun source(value: () -> List<SlideshowSourceItem>) { sources.trySend(value) }
    fun send(command: (SlideshowPlaybackController) -> Unit) {
        if (!commands.trySend(command).isSuccess) scope.launch { commands.send(command) }
    }
    fun start(config: SlideshowConfig, page: Int, preferences: ViewerPreferencesViewModel, pauseAtEnd: Boolean = false) {
        send { it.start(config.copy(muted = preferences.slideshowConfig.value.muted), page, pauseAtEnd) }
    }
    fun toggleMute(preferences: ViewerPreferencesViewModel) {
        val muted = !preferences.slideshowConfig.value.muted
        preferences.setVideoMuted(muted)
        send { owner ->
            owner.setMuted(preferences.slideshowConfig.value.muted)
            owner.interact()
        }
    }
    fun environment(active: Boolean) { environments.trySend(active) }
    fun mediaEvent(request: SlideshowMediaRequest, event: SlideshowMediaEvent) {
        if (event is SlideshowMediaEvent.Progress) progressEvents.trySend(request to event)
        else send { it.mediaEvent(request, event) }
    }
    fun close() { scope.cancel() }
}

@Composable
internal fun rememberSlideshowBinding(
    environmentActive: Boolean,
    onBucketNeeded: (String) -> Unit = {},
    onRetryBucket: (String) -> Unit = {},
    preferences: ViewerPreferencesViewModel = koinViewModel()
): SlideshowBinding {
    val latestNeed by rememberUpdatedState(onBucketNeeded)
    val latestRetry by rememberUpdatedState(onRetryBucket)
    val environment = LocalViewerPlaybackEnvironment.current
    val createBinding = environment?.createBinding
    val binding = remember(createBinding) {
        val need: (String, Boolean) -> Unit = { bucket, retry -> if (retry) latestRetry(bucket) else latestNeed(bucket) }
        createBinding?.invoke(need) ?: SlideshowBinding(need)
    }
    val foreground = if (LocalSlideshowUsesAppForeground.current) {
        AppLifecycle.isForeground.collectAsState().value
    } else true
    val state by binding.uiState.collectAsState()
    val wakeLock = environment?.wakeLock ?: rememberScreenWakeLock()
    LaunchedEffect(binding, preferences) {
        preferences.slideshowConfig.map { it.muted }.distinctUntilChanged().collect {
            binding.send { it.setMuted(preferences.slideshowConfig.value.muted) }
        }
    }
    LaunchedEffect(binding, foreground, environmentActive) {
        binding.environment(foreground && environmentActive)
    }
    val keepAwake = state.keepAwake && foreground && environmentActive
    DisposableEffect(wakeLock, keepAwake) {
        if (keepAwake) wakeLock.acquire()
        onDispose { if (keepAwake) wakeLock.release() }
    }
    DisposableEffect(binding) {
        onDispose(binding::close)
    }
    return binding
}

internal data class SlideshowFadeFrame(val url: String, val motion: SlideshowStillFrame?)

internal class SlideshowPagerTransition {
    val outgoingAlpha = Animatable(0f)
    var outgoing by mutableStateOf<SlideshowFadeFrame?>(null)
}

@Composable
internal fun BindSlideshowPager(
    binding: SlideshowBinding,
    state: SlideshowPlaybackState,
    pager: PagerState,
    currentAsset: Asset?
): SlideshowPagerTransition {
    val transition = remember { SlideshowPagerTransition() }
    val latestCurrent by rememberUpdatedState(currentAsset)
    LaunchedEffect(state.navigationId, state.paused, state.config != null) {
        if (state.config == null || !state.transitioning || pager.pageCount == 0) {
            transition.outgoing = null
            transition.outgoingAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        val id = state.navigationId
        val page = state.page.coerceIn(0, pager.pageCount - 1)
        try {
            when (if (state.paused) SlideshowTransition.CUT else state.config.transition) {
                SlideshowTransition.SLIDE -> pager.animateScrollToPage(page)
                SlideshowTransition.CUT -> pager.scrollToPage(page)
                SlideshowTransition.FADE -> {
                    transition.outgoing = latestCurrent?.let { leaving ->
                        val url = if (leaving.type == AssetType.VIDEO) leaving.thumbnailUrl else leaving.originalUrl
                        val motion = state.outgoingStill?.takeIf {
                            state.config.motion == SlideshowMotion.PAN_AND_ZOOM &&
                                it.request.assetId == leaving.id && it.request.mediaKey == url
                        }
                        SlideshowFadeFrame(url, motion)
                    }
                    transition.outgoingAlpha.snapTo(1f)
                    pager.scrollToPage(page)
                    transition.outgoingAlpha.animateTo(0f, tween(350))
                }
            }
            binding.send { it.navigationFinished(id) }
        } finally {
            transition.outgoing = null
        }
    }
    return transition
}

internal fun staticSlideshowSource(assets: List<Asset>): List<SlideshowSourceItem> =
    assets.map { SlideshowSourceItem(SlideshowSlot.Asset(it.id), it) }
