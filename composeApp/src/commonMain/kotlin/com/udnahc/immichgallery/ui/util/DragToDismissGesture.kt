package com.udnahc.immichgallery.ui.util

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import kotlin.math.abs

/**
 * Google-Photos-style drag-to-dismiss for the photo detail overlay.
 *
 * After the user crosses vertical touch slop, if the first committed movement
 * is downward we enter **dismiss mode**: 2D drag tracking driving the
 * [state], releasing past threshold (or a fast flick) triggers [onDismiss].
 * If the first committed movement is upward we fire [onOpenDetailSheet] once
 * the upward threshold is crossed.
 *
 * Horizontal drags are left alone — `awaitVerticalTouchSlopOrCancellation`
 * only commits on vertical-dominant motion, so the inner HorizontalPager
 * still handles horizontal swipes.
 *
 * @param enabled gates the entire gesture (e.g. false when a detail sheet
 *   is open or slideshow is running).
 * @param isZoomed read at gesture start — skip when the image is pinched-in
 *   so the zoom library's own pan gesture owns the events.
 */
@Composable
fun Modifier.dragToDismiss(
    state: DragToDismissState,
    enabled: Boolean,
    isZoomed: () -> Boolean,
    dismissThresholdPx: Float,
    onDismiss: () -> Unit,
    onOpenDetailSheet: () -> Unit,
): Modifier {
    val latestIsZoomed by rememberUpdatedState(isZoomed)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestOpenDetail by rememberUpdatedState(onOpenDetailSheet)
    return pointerInput(state, enabled, dismissThresholdPx) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (latestIsZoomed()) return@awaitEachGesture

            var slopOverflow = 0f
            val initialDrag =
                awaitVerticalTouchSlopOrMultiTouchCancellation(down) { change, overSlop ->
                    slopOverflow = overSlop
                    change.consume()
                } ?: return@awaitEachGesture

            if (slopOverflow > 0f) {
                state.onDragStart(down.position, size)
                var released = false
                try {
                    released = runDismissLoop(initialDrag, slopOverflow, initialDrag.id, state) {
                        latestDismiss()
                    }
                } finally {
                    if (!released) state.cancel()
                }
            } else {
                runUpwardLoop(initialDrag, slopOverflow, initialDrag.id, dismissThresholdPx) {
                    latestOpenDetail()
                }
            }
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.awaitVerticalTouchSlopOrMultiTouchCancellation(
    down: PointerInputChange,
    onTouchSlopReached: (PointerInputChange, Float) -> Unit,
): PointerInputChange? {
    val pointerId = down.id
    val touchSlop = viewConfiguration.touchSlop
    var total = Offset.Zero

    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.count { it.pressed } > 1) return null
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return null
        if (change.changedToUp()) return null

        val delta = change.positionChange()
        if (delta == Offset.Zero) continue
        total += delta

        val absX = abs(total.x)
        val absY = abs(total.y)
        if (absX > touchSlop && absX > absY) return null
        if (absY > touchSlop) {
            val overSlop = total.y - if (total.y > 0f) touchSlop else -touchSlop
            onTouchSlopReached(change, overSlop)
            return change
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.runDismissLoop(
    initialChange: androidx.compose.ui.input.pointer.PointerInputChange,
    slopOverflow: Float,
    pointerId: PointerId,
    state: DragToDismissState,
    onDismiss: () -> Unit,
): Boolean {
    val velocityTracker = VelocityTracker()
    velocityTracker.addPointerInputChange(initialChange)
    var total = Offset(initialChange.positionChange().x, slopOverflow)
    state.onDrag(total)

    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.count { it.pressed }
        if (pressed > 1) return false
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return false
        if (!change.pressed) {
            if (!change.changedToUp()) return false
            velocityTracker.addPointerInputChange(change)
            val velocity = velocityTracker.calculateVelocity()
            val outcome = state.onRelease(velocity.y)
            if (outcome == DismissOutcome.DISMISS) {
                onDismiss()
            }
            change.consume()
            return true
        }
        val delta = change.positionChange()
        if (delta != Offset.Zero) {
            total += delta
            velocityTracker.addPointerInputChange(change)
            state.onDrag(total)
            change.consume()
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.runUpwardLoop(
    initialChange: androidx.compose.ui.input.pointer.PointerInputChange,
    slopOverflow: Float,
    pointerId: PointerId,
    thresholdPx: Float,
    onOpenDetailSheet: () -> Unit,
) {
    var total = Offset(initialChange.positionChange().x, slopOverflow)
    var fired = false

    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return
        if (change.changedToUp()) {
            if (!fired && total.y < -thresholdPx) {
                onOpenDetailSheet()
            }
            change.consume()
            return
        }
        total += change.positionChange()
        change.consume()
        if (!fired && total.y < -thresholdPx) {
            fired = true
            onOpenDetailSheet()
        }
    }
}
