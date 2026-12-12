package com.udnahc.immichgallery.ui.component

import org.openani.mediamp.PlaybackErrorCode
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.UriMediaData
import kotlin.test.*

class SlideshowVideoEventsTest {
    @Test fun onlyObservedPositiveMediaTimeProducesReadiness() {
        for (position in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertNull(mediaMpSlideshowProgress(position))
        }
        assertEquals(SlideshowMediaEvent.Progress(1_250), mediaMpSlideshowProgress(1_250))
        assertNull(mediaMpSlideshowEvent(PlaybackEvent.ExternalPlayWhenReadyChanged(true)))
        assertNull(mediaMpSlideshowEvent(PlaybackEvent.SeekCompleted(120_000)))
        val media = UriMediaData("https://example.invalid/video.mp4", emptyMap(), MediaExtraFiles.EMPTY)
        assertEquals(SlideshowMediaEvent.Completed, mediaMpSlideshowEvent(PlaybackEvent.MediaEnded(media, 1_000, 1_000)))
        assertEquals(
            SlideshowMediaEvent.Failed,
            mediaMpSlideshowEvent(PlaybackEvent.ErrorOccurred(PlaybackException(PlaybackErrorCode.IO, "unreachable")))
        )
    }

    @Test fun originalStallFallsBackOnceAndFallbackHasBoundedStall() {
        val policy = SlideshowVideoFallbackPolicy()
        assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(4_999, false, false, true))
        assertEquals(SlideshowVideoFallbackDecision.FALLBACK, policy.observe(1, false, false, true))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(14_999, false, false, false))
        assertEquals(SlideshowVideoFallbackDecision.FAILED, policy.observe(1, false, false, false))
    }

    @Test fun progressingPlaybackRemainsUsableAndTerminalFailuresStayBounded() {
        val policy = SlideshowVideoFallbackPolicy()
        assertEquals(SlideshowVideoFallbackDecision.FALLBACK, policy.observe(100, false, true, true))
        // Historical/recovered error-log entries are not terminal AVPlayerItem status.
        repeat(200) { assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(100, true, false, false)) }
        assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(14_999, false, false, false))
        assertEquals(SlideshowVideoFallbackDecision.FAILED, policy.observe(1, false, false, false))
        assertEquals(SlideshowVideoFallbackDecision.FAILED, SlideshowVideoFallbackPolicy().observe(100, false, true, false))
    }

    @Test fun progressRestartsTheStallBudget() {
        val policy = SlideshowVideoFallbackPolicy()
        repeat(5) {
            assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(4_900, false, false, true))
            assertEquals(SlideshowVideoFallbackDecision.WAIT, policy.observe(100, true, false, true))
        }
        assertEquals(SlideshowVideoFallbackDecision.FALLBACK, policy.observe(5_000, false, false, true))
    }

    @Test fun normalReadyStallFallsBackOnceThenPlaybackStallRequiresRetry() {
        val original = NormalVideoWatchdog(canFallback = true)
        val playback = NormalVideoWatchdog(canFallback = false)
        fun NormalVideoWatchdog.sample(elapsed: Long, position: Long?) =
            observe(elapsed, position, failed = false, paused = false, ended = false)

        assertEquals(SlideshowVideoFallbackDecision.WAIT, original.sample(0, 0))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, original.sample(4_999, 0))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, original.sample(1, 100))
        assertEquals(SlideshowVideoFallbackDecision.FALLBACK, original.sample(5_000, 100))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, playback.sample(4_999, null))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, playback.sample(1, 200))
        assertEquals(SlideshowVideoFallbackDecision.WAIT, playback.sample(14_999, 200))
        assertEquals(SlideshowVideoFallbackDecision.FAILED, playback.sample(1, 200))
        assertEquals(SlideshowVideoFallbackDecision.FAILED, NormalVideoWatchdog(false).sample(5_000, null))
    }

    @Test fun normalPauseSeekReentryAndEndDoNotSpendThePlaybackBudget() {
        val watchdog = NormalVideoWatchdog(canFallback = true)
        fun sample(elapsed: Long, position: Long, paused: Boolean = false, ended: Boolean = false) =
            watchdog.observe(elapsed, position, failed = false, paused = paused, ended = ended)

        val wait = SlideshowVideoFallbackDecision.WAIT
        assertEquals(wait, sample(0, 9_000))
        assertEquals(wait, sample(30_000, 9_000, paused = true))
        val oldSeek = watchdog.beginSeek()
        val currentSeek = watchdog.beginSeek()
        watchdog.finishSeek(oldSeek)
        assertEquals(wait, sample(0, 9_000))
        assertEquals(wait, sample(30_000, 9_000))
        watchdog.finishSeek(currentSeek)
        assertEquals(wait, sample(0, 500))
        assertEquals(wait, sample(4_999, 500))
        assertEquals(wait, sample(1, 600))
        assertEquals(wait, sample(4_999, 600))
        watchdog.resetProgress()
        assertEquals(wait, sample(0, 600))
        assertEquals(wait, sample(1, 600))
        assertEquals(wait, sample(30_000, 600, ended = true))
        assertEquals(wait, sample(0, 0))
        assertEquals(SlideshowVideoFallbackDecision.FALLBACK, sample(5_000, 0))
    }
}
