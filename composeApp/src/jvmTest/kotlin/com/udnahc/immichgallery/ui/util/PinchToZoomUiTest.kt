package com.udnahc.immichgallery.ui.util

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import org.junit.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PinchToZoomUiTest {
    @Test
    fun ongoingPinchUsesUpdatedInputsAndConsumesBothPointers() = runComposeUiTest {
        val initialHeights = mutableListOf<Float>()
        val updatedHeights = mutableListOf<Float>()
        val consumedMoves = mutableListOf<List<Boolean>>()
        var currentRowHeight by mutableStateOf(200f)
        var bounds by mutableStateOf(RowHeightBounds(100f, 220f))
        var onRowHeightChanged by mutableStateOf<(Float) -> Unit>({ initialHeights.add(it) })

        setContent {
            Box(
                Modifier.size(200.dp).testTag("pinch-target")
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val changes = awaitPointerEvent(PointerEventPass.Final).changes
                                val bothPointersMoved = changes.size == 2 && changes.all {
                                    it.pressed && it.position != it.previousPosition
                                }
                                if (bothPointersMoved) {
                                    consumedMoves.add(changes.map { it.isConsumed })
                                }
                            }
                        }
                    }
                    .pinchToZoomRowHeight(currentRowHeight, bounds, onRowHeightChanged)
            )
        }

        val target = onNodeWithTag("pinch-target")
        target.performTouchInput {
            down(0, center - Offset(width * 0.1f, 0f))
            down(1, center + Offset(width * 0.1f, 0f))
            updatePointerTo(0, center - Offset(width * 0.2f, 0f))
            updatePointerTo(1, center + Offset(width * 0.2f, 0f))
            move()
        }
        runOnIdle {
            assertEquals(listOf(220f), initialHeights)
            currentRowHeight = 150f
            bounds = RowHeightBounds(140f, 240f)
            onRowHeightChanged = { updatedHeights.add(it) }
        }
        waitForIdle()
        target.performTouchInput {
            updatePointerTo(0, center - Offset(width * 0.05f, 0f))
            updatePointerTo(1, center + Offset(width * 0.05f, 0f))
            move()
            up(0)
            up(1)
        }

        runOnIdle {
            assertEquals(listOf(220f), initialHeights)
            assertEquals(listOf(140f), updatedHeights)
            assertEquals(listOf(listOf(true, true), listOf(true, true)), consumedMoves)
        }
    }
}
