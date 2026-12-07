package com.udnahc.immichgallery.di

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.domain.action.auth.ReplaceServerSessionAction
import com.udnahc.immichgallery.domain.action.auth.ServerScopedStateClearer
import com.udnahc.immichgallery.test.TestSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(DelicateCoilApi::class)
class CoilSingletonImageLoaderJvmTest {
    @Test
    fun desktopUsesStableImageLoaderContext() {
        val context = PlatformContext.INSTANCE

        assertSame(context, stableImageLoaderContext(context))
    }

    @Test
    fun controllerReplacesActualCoilSingletonSlot() = runTest {
        val context = PlatformContext.INSTANCE
        val preExisting = ImageLoader.Builder(context).build()
        val initial = ImageLoader.Builder(context).build()
        val replacement = ImageLoader.Builder(context).build()
        val restored = ImageLoader.Builder(context).build()
        val controller = createCoilImageCacheController()
        controller.close()
        SingletonImageLoader.setUnsafe(preExisting)
        try {
            controller.registerInitial(
                createInitial = { ManagedImageLoader(initial) },
                createReplacement = { ManagedImageLoader(replacement) }
            )
            assertSame(initial, SingletonImageLoader.get(context))

            controller.rotateAndClearAround {}

            assertSame(replacement, SingletonImageLoader.get(context))
        } finally {
            controller.close()
            preExisting.shutdown()
            preExisting.diskCache?.shutdown()
            SingletonImageLoader.setUnsafe(restored)
        }
    }

    @Test
    fun initialCacheIsLazyAndUnusableReplacementAbortsCredentialCommit() = runTest {
        verifyReplacementFailure(readOnlyDirectory = false)
    }

    @Test
    fun existingReadOnlyCacheDirectoryAbortsReplacementBeforeCredentialCommit() = runTest {
        verifyReplacementFailure(readOnlyDirectory = true)
    }

    @Test
    fun writableReplacementCacheKeepsExistingEntriesAndRemovesItsProbe() {
        val directory = Files.createTempDirectory("immichgallery-coil-probe").toFile()
        try {
            val existing = directory.resolve("entry").apply { writeText("cached") }
            imageDiskCacheInitializer(FileSystem.SYSTEM, deferDiskCacheDirectoryCreation = false) {
                directory.toOkioPath()
            }
            assertEquals(listOf(existing), directory.listFiles()?.toList())
            assertEquals("cached", existing.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun verifyReplacementFailure(readOnlyDirectory: Boolean) {
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val root = Files.createTempDirectory("immichgallery-coil").toFile()
        val initialDirectory = root.resolve("initial")
        val blocked = root.resolve("replacement")
        val client = HttpClient(MockEngine { error("No network request expected") })
        val settings = TestSettings()
        val config = ServerConfigRepository(settings).apply { replaceSession("http://old", "old-key") }
        val controller = createCoilImageCacheController()
        try {
            if (readOnlyDirectory) {
                assertTrue(blocked.mkdir())
                assumeTrue("Host cannot set directory permissions", blocked.setWritable(false, false))
                assumeFalse("Host bypasses directory write permissions", blocked.canWrite())
            } else {
                blocked.writeText("occupied")
            }
            val loader = controller.registerInitial(
                createInitial = {
                    createJvmImageLoader(context, client, config, true, initialDirectory.toOkioPath())
                },
                createReplacement = {
                    createJvmImageLoader(context, client, config, false, blocked.toOkioPath())
                }
            )
            assertFalse(initialDirectory.exists())
            assertNotNull(loader.imageLoader.diskCache)
            assertTrue(initialDirectory.isDirectory)

            var cleared = false
            val replace = ReplaceServerSessionAction(config, SessionStateRepository(), controller,
                ServerScopedStateClearer(listOf({ cleared = true })))
            assertIs<IOException>(replace("http://new", "new-key").exceptionOrNull())
            assertFalse(cleared)
            assertEquals("http://old", config.getServerUrl())
            assertEquals("old-key", ServerConfigRepository(settings).getApiKey())
        } finally {
            if (readOnlyDirectory) blocked.setWritable(true)
            controller.close()
            SingletonImageLoader.setUnsafe(previous)
            client.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun managedLoaderClosesLoaderDiskCacheAndOwnedResourcesInOrder() {
        val context = PlatformContext.INSTANCE
        val imageLoader = ImageLoader.Builder(context).build()
        val events = mutableListOf<String>()
        val managed = ManagedImageLoader(
            imageLoader = imageLoader,
            stopImageLoader = { events += "loader" },
            closeDiskCache = { events += "disk" },
            closeOwnedResources = { events += "network" }
        )

        managed.shutdown()

        assertEquals(listOf("loader", "disk", "network"), events)
        imageLoader.shutdown()
        imageLoader.diskCache?.shutdown()
    }
}
