package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.domain.action.settings.SetSlideshowConfigAction
import com.udnahc.immichgallery.domain.usecase.settings.GetSlideshowConfigUseCase
import com.udnahc.immichgallery.test.TestSettings
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.ic_volume_off
import immichgallery.composeapp.generated.resources.ic_volume_on
import org.jetbrains.compose.resources.painterResource
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class VideoMutePreferencesUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun controlsAndGestureShareSavedMuteWithRetainedNewAndRestartedPlayers() {
        val settings = TestSettings()
        fun preferences(): ViewerPreferencesViewModel {
            val repository = ServerConfigRepository(settings)
            return ViewerPreferencesViewModel(GetSlideshowConfigUseCase(repository), SetSlideshowConfigAction(repository))
        }
        var preferences by mutableStateOf(preferences())
        var page by mutableStateOf(0)
        lateinit var current: NormalVideoPlaybackState
        lateinit var retained: NormalVideoPlaybackState
        compose.setContent {
            val first = rememberNormalVideoPlaybackState(page, preferences = preferences)
            val second = rememberNormalVideoPlaybackState("retained", preferences = preferences)
            SideEffect {
                current = first
                retained = second
                first.ready(first.retryAttempt)
            }
            MaterialTheme {
                Column(Modifier.background(Color.Black)) {
                    NormalVideoControls(first, visible = true, onPlayPause = {},
                        onMuteToggle = { first.muted = !first.muted }, onSeek = {},
                        onInteraction = {}, onHoldChange = { _, _ -> })
                    MuteIconReference(first.muted)
                }
            }
        }
        compose.runOnIdle { assertTrue(current.muted); assertTrue(retained.muted) }
        compose.assertMuteIcon(muted = true)
        compose.onNodeWithContentDescription("Unmute video").performClick()
        compose.assertMuteIcon(muted = false)
        compose.runOnIdle {
            assertFalse(current.muted)
            assertFalse(retained.muted)
            assertFalse(ServerConfigRepository(settings).getSlideshowConfig().muted)
        }
        val old = current
        compose.runOnIdle { page++ }
        compose.runOnIdle { assertNotSame(old, current); assertFalse(current.muted) }
        compose.onNodeWithContentDescription("Mute video").performClick()
        compose.runOnIdle { preferences = preferences() } // Recreate persistence and UI owners.
        compose.runOnIdle {
            assertTrue(current.muted)
            assertTrue(retained.muted)
            current.adjustVolume(0.4f, unmute = { current.muted = false }, setVolume = {})
        }
        compose.runOnIdle {
            assertFalse(retained.muted)
            assertEquals(0.4f, current.effectiveVolume)
            assertFalse(ServerConfigRepository(settings).getSlideshowConfig().muted)
            // A slideshow/options change updates already-created normal players too.
            preferences.setSlideshowConfig(preferences.slideshowConfig.value.copy(muted = true))
        }
        compose.runOnIdle { assertTrue(current.muted); assertTrue(retained.muted) }
    }
}

@Composable
internal fun MuteIconReference(muted: Boolean) {
    Icon(painterResource(if (muted) Res.drawable.ic_volume_off else Res.drawable.ic_volume_on),
        contentDescription = null, modifier = Modifier.testTag("reference volume icon"), tint = Color.White)
    Icon(painterResource(if (muted) Res.drawable.ic_volume_on else Res.drawable.ic_volume_off),
        contentDescription = null, modifier = Modifier.testTag("opposite volume icon"), tint = Color.White)
}

internal fun SemanticsNodeInteractionsProvider.assertMuteIcon(muted: Boolean) {
    fun SemanticsNodeInteraction.whitePixels(): List<Boolean> {
        val image = captureToImage().toPixelMap()
        return List(image.width * image.height) { index ->
            val pixel = image[index % image.width, index / image.width]
            pixel.red * pixel.alpha > 0.5f
        }
    }
    val action = if (muted) "Unmute video" else "Mute video"
    val expected = onNodeWithTag("reference volume icon").whitePixels()
    val opposite = onNodeWithTag("opposite volume icon").whitePixels()
    val actual = onNodeWithContentDescription(action, useUnmergedTree = true).whitePixels()
    assertEquals(expected.size, actual.size, action)
    val diffExpected = expected.indices.count { expected[it] != actual[it] }
    val diffOpposite = opposite.indices.count { opposite[it] != actual[it] }
    assertTrue(
        diffExpected <= expected.size / 20 && diffExpected * 2 < diffOpposite,
        "$action icon mismatch: diffExpected=$diffExpected diffOpposite=$diffOpposite total=${expected.size}"
    )
}
