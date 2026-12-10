package com.udnahc.immichgallery.domain.action.auth

import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.test.TestSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ClearServerConfigActionTest {
    @Test
    fun logoutExcludesAndJoinsActiveOperationsBeforeClearing() = runTest {
        val sessionStateRepository = SessionStateRepository()
        val started = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val operation = launch {
            sessionStateRepository.withOperation {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    events += "operation-finished"
                }
            }
        }
        started.await()
        val action = ClearServerConfigAction(
            mutate = sessionStateRepository::mutate,
            rotateImageCache = { block -> block() },
            clearServerState = { events += "caches" },
            clearConfiguration = {
                events += "configuration"
                ({ _: Throwable -> })
            }
        )

        assertTrue(action().isSuccess)
        operation.join()

        assertEquals(listOf("operation-finished", "caches", "configuration"), events)
    }

    @Test
    fun serverScopedClearUsesExactOrderedNonImageCacheSet() = runTest {
        val events = mutableListOf<String>()
        val clearer = ServerScopedStateClearer(
            listOf(
                { events += "timeline" },
                { events += "albums" },
                { events += "people" },
                { events += "assets-sync" },
                { events += "detail-mosaic" },
                { events += "timeline-mosaic" },
                { events += "server-status" },
                { events += "api-runtime" }
            )
        )

        clearer.clear()

        assertEquals(
            listOf(
                "timeline",
                "albums",
                "people",
                "assets-sync",
                "detail-mosaic",
                "timeline-mosaic",
                "server-status",
                "api-runtime"
            ),
            events
        )
    }

    @Test
    fun configurationClearsOnlyAfterCaches() = runTest {
        val events = mutableListOf<String>()
        val action = ClearServerConfigAction(
            mutate = { block -> events += "mutation"; block() },
            rotateImageCache = { block ->
                events += "image-stop-clear"
                try {
                    block()
                } finally {
                    events += "image-install"
                }
            },
            clearServerState = { events += "caches" },
            clearConfiguration = {
                events += "configuration"
                ({ _: Throwable -> })
            }
        )

        assertTrue(action().isSuccess)
        assertEquals(
            listOf(
                "mutation",
                "image-stop-clear",
                "caches",
                "configuration",
                "image-install"
            ),
            events
        )
    }

    @Test
    fun cacheFailureKeepsConfiguration() = runTest {
        var configurationCleared = false
        var imageLoaderRestored = false
        val action = ClearServerConfigAction(
            mutate = { block -> block() },
            rotateImageCache = { block ->
                try {
                    block()
                } finally {
                    imageLoaderRestored = true
                }
            },
            clearServerState = { error("cache failure") },
            clearConfiguration = {
                configurationCleared = true
                ({ _: Throwable -> })
            }
        )

        assertTrue(action().isFailure)
        assertEquals(false, configurationCleared)
        assertTrue(imageLoaderRestored)
    }

    @Test
    fun removalFailureRestoresEverySettingAndTheLiveConfiguration() = runTest {
        val backing = TestSettings()
        val failure = IllegalStateException("settings removal failed")
        var removals = 0
        val settings = object : Settings by backing {
            override fun remove(key: String) {
                backing.remove(key)
                if (++removals == 2) throw failure
            }
        }
        val config = ServerConfigRepository(settings)
        val view = ViewConfig(mosaicEnabled = false, mosaicColumnCount = 7)
        config.replaceSession("https://immich.example", "old-key")
        config.setTimelineGroupSize("DAY")
        config.setViewConfig(view)
        config.setGridColumns(9)
        settings.putLong("legacy_server_setting", 42L)
        val originalKeys = settings.keys.toSet()
        val action = ClearServerConfigAction(
            mutate = SessionStateRepository()::mutate,
            rotateImageCache = { block -> block() },
            clearServerState = {},
            clearConfiguration = config::clear
        )

        assertSame(failure, action().exceptionOrNull())

        assertEquals(2, removals)
        assertEquals(originalKeys, settings.keys)
        assertEquals(42L, settings.getLongOrNull("legacy_server_setting"))
        for (repository in listOf(config, ServerConfigRepository(settings))) {
            assertEquals("https://immich.example", repository.getServerUrl())
            assertEquals("old-key", repository.getApiKey())
            assertEquals("DAY", repository.observeTimelineGroupSize().value)
            assertEquals(view, repository.observeViewConfig().value)
            assertEquals(9, repository.getGridColumns())
        }
    }

    @Test
    fun loaderInstallFailureRestoresCredentialsAndPreservesNewPreferences() = runTest {
        val settings = TestSettings()
        val config = ServerConfigRepository(settings)
        val oldView = ViewConfig(mosaicEnabled = false, mosaicColumnCount = 7)
        val newView = ViewConfig(mosaicColumnCount = 5)
        config.replaceSession("https://immich.example", "old-key")
        config.setTimelineGroupSize("DAY")
        config.setViewConfig(oldView)
        config.setGridColumns(9)
        val failure = IllegalStateException("loader installation failed")
        val action = ClearServerConfigAction(
            mutate = SessionStateRepository()::mutate,
            rotateImageCache = { block ->
                block()
                assertFalse(config.isLoggedIn())
                assertEquals("MONTH", config.observeTimelineGroupSize().value)
                assertEquals(ViewConfig(), config.observeViewConfig().value)
                config.setTimelineGroupSize("MONTH")
                config.setViewConfig(newView)
                throw failure
            },
            clearServerState = {},
            clearConfiguration = config::clear
        )

        assertSame(failure, action().exceptionOrNull())

        for (repository in listOf(config, ServerConfigRepository(settings))) {
            assertEquals("https://immich.example", repository.getServerUrl())
            assertEquals("old-key", repository.getApiKey())
            assertEquals("MONTH", repository.observeTimelineGroupSize().value)
            assertEquals(newView, repository.observeViewConfig().value)
            assertEquals(9, repository.getGridColumns())
        }
    }

    @Test
    fun cancellationPropagates() = runTest {
        val action = ClearServerConfigAction(
            mutate = { block -> block() },
            rotateImageCache = { block -> block() },
            clearServerState = { throw CancellationException("cancelled") },
            clearConfiguration = { {} }
        )

        assertFailsWith<CancellationException> { action() }
    }
}
