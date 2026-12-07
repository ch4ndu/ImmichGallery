package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.AsyncImage
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.SlideshowConfig
import com.udnahc.immichgallery.domain.model.SlideshowMotion
import com.udnahc.immichgallery.domain.model.SlideshowTransition
import com.udnahc.immichgallery.domain.model.SlideshowVideoPolicy
import kotlinx.coroutines.Dispatchers
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(DelicateCoilApi::class)
class SlideshowImageHandoffUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun initialDetailRequestSharesPrefetchCacheKeyAndRetriesHaveTheirOwnKey() =
        AssetPageContentTest().checkDetailRequestCacheKeys(PlatformContext.INSTANCE)

    @Test
    fun outgoingPoseSurvivesNavigationAndIncomingPoseSurvivesSettling() =
        withImageFixture { directory, file ->
            val assets = listOf("a", "b").map { viewerFixtureAsset(it).copy(originalUrl = file.absolutePath) }
            var now = 0L
            val controller = SlideshowPlaybackController({ now }, { _, _ -> })
            val config = SlideshowConfig(durationSeconds = 5, motion = SlideshowMotion.PAN_AND_ZOOM,
                transition = SlideshowTransition.SLIDE)
            controller.updateSource(staticSlideshowSource(assets))
            controller.start(config, 0)
            val initialRequest = requireNotNull(controller.state.value.request)
            controller.navigationFinished(controller.state.value.navigationId)
            controller.mediaEvent(initialRequest, SlideshowMediaEvent.ImageReady)
            now = 2_000L
            controller.tick()
            var playback by mutableStateOf(controller.state.value)
            var settled by mutableStateOf(0)
            val ready = CopyOnWriteArrayList<String>()
            compose.setContent {
                Row {
                    assets.forEachIndexed { index, asset ->
                        Box(Modifier.size(200.dp).testTag(asset.id)) {
                            SlideshowAssetPage(asset, index == settled, config, {}, "", playback,
                                { playback.motionProgress }, { request, event ->
                                    if (event == SlideshowMediaEvent.ImageReady) ready.add(requireNotNull(request.assetId))
                                })
                        }
                    }
                }
            }
            compose.waitUntil { "a" in ready }
            compose.mainClock.advanceTimeBy(300)
            val outgoingBefore = snapshot("a", directory, "outgoing-before")
            compose.runOnIdle {
                controller.next()
                playback = controller.state.value
            }
            compose.waitUntil { "b" in ready }
            compose.mainClock.advanceTimeBy(300)
            val outgoingAfter = snapshot("a", directory, "outgoing-during-slide")
            assertPixelsEqual(outgoingBefore, outgoingAfter)
            val incomingBefore = snapshot("b", directory, "incoming-before-settle")
            compose.runOnIdle {
                settled = 1
                controller.navigationFinished(controller.state.value.navigationId)
                playback = controller.state.value
            }
            val incomingAfter = snapshot("b", directory, "incoming-after-settle")
            assertPixelsEqual(incomingBefore, incomingAfter)
            assertTrue(ready.containsAll(listOf("a", "b")))
        }

    @Test
    fun firstFadeFrameFreezesTheMovingStillAndLeavingVideoUsesItsOwnThumbnail() =
        withImageFixture { directory, file ->
            val videoImage = checkerboard(File(directory, "video.png"), Color.GREEN, Color.RED)
            val still = viewerFixtureAsset("still").copy(originalUrl = file.absolutePath)
            val video = viewerFixtureAsset("video", AssetType.VIDEO).copy(thumbnailUrl = videoImage.absolutePath)
            val assets = listOf(still, video)
            val config = SlideshowConfig(motion = SlideshowMotion.PAN_AND_ZOOM,
                transition = SlideshowTransition.FADE, videoPolicy = SlideshowVideoPolicy.PLAY)
            var now = 0L
            val binding = SlideshowBinding({ _, _ -> }, Dispatchers.Main.immediate, { now }, automaticTicks = false)
            lateinit var transition: SlideshowPagerTransition
            var composedFadeUrl: String? = null
            var settledPage = 0
            try {
                compose.setContent {
                    val playback by binding.uiState.collectAsState()
                    val progress = binding.state.collectAsState()
                    val pager = rememberPagerState { assets.size }
                    val fade = BindSlideshowPager(binding, playback, pager, assets[pager.settledPage])
                    val frame = fade.outgoing
                    val settled = pager.settledPage
                    SideEffect {
                        transition = fade
                        composedFadeUrl = frame?.url
                        settledPage = settled
                    }
                    Row {
                        Box(Modifier.size(200.dp).testTag("presented")) {
                            HorizontalPager(pager, modifier = Modifier.fillMaxSize()) { page ->
                                if (assets[page].type == AssetType.VIDEO) {
                                    // Stand in for native playback with the same identifiable video thumbnail.
                                    AsyncImage(video.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                } else {
                                    SlideshowAssetPage(still, page == settled, config, {}, "", playback,
                                        { progress.value.motionProgress }, binding::mediaEvent)
                                }
                            }
                            // Isolate the fade pixels even if the pager still has the old image mounted.
                            if (frame != null) Box(Modifier.fillMaxSize().background(ComposeColor.Yellow))
                            SlideshowFadeLayer(fade)
                        }
                        Box(Modifier.size(200.dp).testTag("fitted")) {
                            AsyncImage(still.originalUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    }
                }
                compose.runOnIdle {
                    binding.source { staticSlideshowSource(assets) }
                    binding.send { it.start(config, 0) }
                }
                compose.waitUntil(5_000) { binding.state.value.ready && !binding.state.value.transitioning }
                compose.runOnIdle { now = 2_000; binding.send { it.tick() } }
                compose.mainClock.advanceTimeBy(300)
                assertEquals(0.4f, binding.state.value.motionProgress)
                val leaving = snapshot("presented", directory, "before-fade")
                val fitted = snapshot("fitted", directory, "plain-fit")
                assertFalse(samePixels(leaving, fitted), "The moving image must differ from a plain fitted image")

                fun firstFadeFrame(url: String, destination: Int): BufferedImage {
                    compose.mainClock.autoAdvance = false
                    compose.runOnIdle {
                        assertNull(transition.outgoing)
                        binding.send { it.next() }
                    }
                    compose.mainClock.advanceTimeUntil(1_000) { composedFadeUrl == url }
                    compose.runOnIdle {
                        assertEquals(destination, settledPage)
                        assertEquals(1f, transition.outgoingAlpha.value)
                        assertTrue(binding.state.value.transitioning)
                    }
                    // Capture immediately on the paused clock, before a later frame can hide a bad handoff.
                    return compose.onNodeWithTag("presented").captureToImage().toAwtImage()
                }
                assertPixelsEqual(leaving, firstFadeFrame(still.originalUrl, 1))
                compose.mainClock.autoAdvance = true
                compose.waitUntil(5_000) { !binding.state.value.transitioning }
                val videoThumbnail = snapshot("presented", directory, "before-leaving-video")
                assertEquals(Color.GREEN.rgb, videoThumbnail.getRGB(videoThumbnail.width / 20, videoThumbnail.height / 20))
                assertPixelsEqual(videoThumbnail, firstFadeFrame(video.thumbnailUrl, 0))
                assertNull(binding.state.value.outgoingStill)
            } finally {
                compose.mainClock.autoAdvance = true
                binding.close()
            }
        }

    private fun withImageFixture(block: (File, File) -> Unit) {
        val directory = File("build/reports/slideshow-image-handoff").apply { mkdirs() }
        val file = checkerboard(File(directory, "source.png"), Color.CYAN, Color.MAGENTA)
        val previousLoader = SingletonImageLoader.get(PlatformContext.INSTANCE)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            block(directory, file)
        } finally {
            SingletonImageLoader.setUnsafe(previousLoader)
            loader.shutdown()
        }
    }

    private fun checkerboard(file: File, first: Color, second: Color): File {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        for (y in 0 until 10) for (x in 0 until 10) {
            graphics.color = if ((x + y) % 2 == 0) first else second
            graphics.fillRect(x * 20, y * 20, 20, 20)
        }
        graphics.dispose()
        ImageIO.write(image, "png", file)
        return file
    }

    private fun snapshot(tag: String, directory: File, name: String): BufferedImage {
        // Coil's crossfade uses its own clock; wait for full opacity before
        // comparing geometry rather than comparing two different fade frames.
        compose.waitUntil {
            val frame = compose.onNodeWithTag(tag).captureToImage().toAwtImage()
            frame.getRGB(frame.width / 2, frame.height / 2).ushr(24) == 255
        }
        return compose.onNodeWithTag(tag).captureToImage().toAwtImage().also {
            ImageIO.write(it, "png", File(directory, "$name.png"))
        }
    }

    private fun assertPixelsEqual(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        assertTrue(samePixels(expected, actual), "The still image changed pose during the navigation handoff")
    }

    private fun samePixels(expected: BufferedImage, actual: BufferedImage): Boolean {
        val before = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val after = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        return before.contentEquals(after)
    }
}
