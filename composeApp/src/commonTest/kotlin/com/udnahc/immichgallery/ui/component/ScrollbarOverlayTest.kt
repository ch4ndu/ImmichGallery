package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScrollbarOverlayTest {
    // The existing JVM Compose rule supplies the window and reads the real thumb semantics.
    internal fun checkReplacedInputs(
        setContent: (@Composable () -> Unit) -> Unit,
        readThumbProgress: () -> Float?
    ) {
        var list by mutableStateOf(LazyListState(20))
        var estimate by mutableStateOf<Int?>(100)
        var provider by mutableStateOf<(() -> Float)?>(null)
        setContent {
            ScrollbarOverlay(list, Modifier.size(200.dp), 0.dp, 0.dp, estimate, provider) {
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(100) { Spacer(Modifier.height(20.dp)) }
                }
            }
        }
        fun assertFraction(expected: Float) =
            assertEquals(expected, assertNotNull(readThumbProgress()), absoluteTolerance = 0.0051f)

        assertFraction(0.2f)
        list = LazyListState(60)
        assertFraction(0.6f)
        estimate = 200
        assertFraction(0.3f)
        provider = { 0.75f }
        assertFraction(0.75f)
        provider = { 0.25f }
        assertFraction(0.25f)
        provider = null
        assertFraction(0.3f)
        estimate = 9
        assertNull(readThumbProgress())
        estimate = null
        assertFraction(0.6f)
    }

    @Test
    fun accessibilityProgressClampsAndUsesDragCallbackOrder() {
        listOf(
            -0.25f to 0f,
            0.4f to 0.4f,
            1.25f to 1f
        ).forEach { (target, expected) ->
            val events = mutableListOf<String>()

            assertTrue(
                dispatchScrollbarProgressAction(
                    target = target,
                    onStarted = { events += "start" },
                    onFraction = { events += "fraction:$it" },
                    onStopped = { events += "stop:$it" }
                )
            )

            assertEquals(
                listOf("start", "fraction:$expected", "stop:$expected"),
                events
            )
        }
    }
}
