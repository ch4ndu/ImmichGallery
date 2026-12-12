package com.udnahc.immichgallery.ui.component

import com.udnahc.immichgallery.domain.model.SLIDESHOW_MEDIA_WAIT_MILLIS
import org.openani.mediamp.PlaybackEvent

/**
 * MediaMP positions are milliseconds. Only an observed positive position is slideshow progress;
 * Ready, duration and play commands are not.
 */
internal fun mediaMpSlideshowProgress(positionMillis: Long): SlideshowMediaEvent? =
    positionMillis.takeIf { it > 0 }?.let(SlideshowMediaEvent::Progress)

/** Edge events of the request-bound player: natural end completes, a fatal error fails. */
internal fun mediaMpSlideshowEvent(event: PlaybackEvent): SlideshowMediaEvent? = when (event) {
    is PlaybackEvent.MediaEnded -> SlideshowMediaEvent.Completed
    is PlaybackEvent.ErrorOccurred -> SlideshowMediaEvent.Failed
    else -> null
}


internal enum class SlideshowVideoFallbackDecision { WAIT, FALLBACK, FAILED }

/** Called only for active playback observation intervals; one source fallback per visit. */
internal class SlideshowVideoFallbackPolicy {
    private var stalledMillis = 0L
    private var usedFallback = false

    fun resetStall() { stalledMillis = 0L }

    fun observe(
        activeMillis: Long,
        advancing: Boolean,
        failed: Boolean,
        canFallback: Boolean,
        opening: Boolean = false
    ): SlideshowVideoFallbackDecision {
        stalledMillis = if (advancing) 0 else stalledMillis + activeMillis
        val fallbackAvailable = canFallback && !usedFallback
        val timeout = if (opening || fallbackAvailable) 5_000L else SLIDESHOW_MEDIA_WAIT_MILLIS
        if (!failed && stalledMillis < timeout) return SlideshowVideoFallbackDecision.WAIT
        return if (fallbackAvailable) {
            usedFallback = true
            stalledMillis = 0
            SlideshowVideoFallbackDecision.FALLBACK
        } else SlideshowVideoFallbackDecision.FAILED
    }
}

/** Returning to a retained page resets elapsed time while preserving its source choice. */
internal class NormalVideoWatchdog(private val canFallback: Boolean) {
    private val policy = SlideshowVideoFallbackPolicy()
    private var lastPosition: Long? = null
    private var pendingSeek: Any? = null

    fun resetProgress() {
        lastPosition = null
        policy.resetStall()
    }

    fun beginSeek(): Any {
        resetProgress()
        return Any().also { pendingSeek = it }
    }

    fun finishSeek(token: Any) {
        if (pendingSeek === token) pendingSeek = null
    }

    /** A null position means the item has not reported Ready on this observation. */
    fun observe(
        elapsedMillis: Long,
        positionMillis: Long?,
        failed: Boolean,
        paused: Boolean,
        ended: Boolean
    ): SlideshowVideoFallbackDecision {
        if (ended || (!failed && (paused || pendingSeek != null))) {
            resetProgress()
            return SlideshowVideoFallbackDecision.WAIT
        }
        val previous = lastPosition
        val advancing = positionMillis != null && (previous == null || positionMillis > previous)
        if (advancing) lastPosition = positionMillis
        return policy.observe(elapsedMillis, advancing, failed, canFallback, opening = lastPosition == null)
    }
}
