package com.udnahc.immichgallery.ui.util

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.udnahc.immichgallery.domain.model.RowHeightBounds

private const val ZOOM_STEP_THRESHOLD = 1.3f
internal const val ZOOM_IN_FACTOR = 1.25f
internal const val ZOOM_OUT_FACTOR = 0.8f

@Composable
fun Modifier.pinchToZoomRowHeight(
    currentHeight: Float,
    bounds: RowHeightBounds,
    onHeightChanged: (Float) -> Unit
): Modifier {
    val latestHeight by rememberUpdatedState(currentHeight)
    val latestBounds by rememberUpdatedState(bounds)
    val latestOnHeightChanged by rememberUpdatedState(onHeightChanged)
    return this.pointerInput(Unit) {
        var zoomAccumulator = 1f
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var previousDistance = 0f
            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.size >= 2) {
                    val dist = (pressed[0].position - pressed[1].position).getDistance()
                    if (previousDistance > 0f && dist > 0f) {
                        val zoom = dist / previousDistance
                        zoomAccumulator *= zoom
                        if (zoomAccumulator > ZOOM_STEP_THRESHOLD) {
                            val newHeight = (latestHeight * ZOOM_IN_FACTOR)
                                .coerceIn(latestBounds.min, latestBounds.max)
                            latestOnHeightChanged(newHeight)
                            zoomAccumulator = 1f
                        } else if (zoomAccumulator < 1f / ZOOM_STEP_THRESHOLD) {
                            val newHeight = (latestHeight * ZOOM_OUT_FACTOR)
                                .coerceIn(latestBounds.min, latestBounds.max)
                            latestOnHeightChanged(newHeight)
                            zoomAccumulator = 1f
                        }
                    }
                    previousDistance = dist
                    event.changes.forEach { it.consume() }
                } else {
                    previousDistance = 0f
                }
            } while (event.changes.any { it.pressed })
        }
    }
}
