package com.udnahc.immichgallery.domain.action.auth

import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.repository.API_KEY_KEY
import com.udnahc.immichgallery.data.repository.GRID_COLUMNS_KEY
import com.udnahc.immichgallery.data.repository.LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY
import com.udnahc.immichgallery.data.repository.VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY
import com.udnahc.immichgallery.domain.model.DEFAULT_GRID_COLUMN_COUNT
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.SlideshowConfig
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.test.TestSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReplaceServerSessionActionTest {
    private val settings = TestSettings()
    private val config = ServerConfigRepository(settings)
    private val session = SessionStateRepository()
    private val savedView = ViewConfig(mosaicEnabled = false, mosaicColumnCount = 5)
    private val slideshow = SlideshowConfig(durationSeconds = 17)

    @Test
    fun identicalNormalizedLoginLeavesAdmittedWorkAndItsStampIntact() = runTest {
        config.replaceSession("https://old.example/", "key")
        val stamp = session.awaitAdmittedStamp()
        val resume = CompletableDeferred<Unit>()
        val active = async(start = CoroutineStart.UNDISPATCHED) {
            session.withOperation { token ->
                resume.await()
                session.withCommit(token) { "committed" }
            }
        }
        try {
            action(clear = { error("Equal login cleared state") })("https://old.example", "key").getOrThrow()
            assertEquals(stamp, session.awaitAdmittedStamp())
            assertTrue(active.isActive)
        } finally {
            resume.complete(Unit)
        }
        assertEquals("committed", active.await())
    }

    @Test
    fun identicalLoginQueuedBehindLogoutRechecksTheClearedIdentity() = runTest {
        config.replaceSession("https://old.example", "key")
        val clearing = CompletableDeferred<Unit>()
        val finishLogout = CompletableDeferred<Unit>()
        val logout = ClearServerConfigAction(
            mutate = session::mutate, rotateImageCache = { it() },
            clearServerState = { clearing.complete(Unit); finishLogout.await() },
            clearConfiguration = config::clear
        )
        val pendingLogout = async { logout().getOrThrow() }
        clearing.await()
        val pendingLogin = async(start = CoroutineStart.UNDISPATCHED) {
            action()("https://old.example", "key").getOrThrow()
        }
        try {
            assertFalse(pendingLogin.isCompleted)
        } finally {
            finishLogout.complete(Unit)
        }
        pendingLogout.await()
        pendingLogin.await()
        assertTrue(config.isLoggedIn())
        assertEquals(2L, session.ownerEpochSnapshot())
    }

    @Test
    fun changingEitherCredentialClearsOnlyServerSettingsAndResetsLivePreferences() = runTest {
        config.replaceSession("https://old.example", "old-key")
        val groupFlow = config.observeTimelineGroupSize()
        val viewFlow = config.observeViewConfig()
        for ((url, key) in listOf("https://new.example" to "old-key", "https://new.example" to "new-key")) {
            seedPreferences(config)
            val previous = config.currentSession()
            var cleared = false
            val replace = action(
                rotate = { save ->
                    save()
                    assertTrue(cleared)
                    assertEquals(key, config.getApiKey())
                },
                clear = { assertEquals(previous, config.currentSession()); cleared = true }
            )
            replace("$url/", key).getOrThrow()

            assertEquals(url, config.getServerUrl())
            assertEquals("MONTH", groupFlow.value)
            assertEquals(ViewConfig(), viewFlow.value)
            assertEquals(DEFAULT_GRID_COLUMN_COUNT, config.getGridColumns())
            RowHeightScope.entries.forEach { assertEquals(DEFAULT_TARGET_ROW_HEIGHT, config.getTargetRowHeight(it)) }
            assertFalse(settings.hasKey("legacy"))
            assertFalse(settings.hasKey(LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY))
            assertEquals(slideshow, config.observeSlideshowConfig().value)
            assertEquals(slideshow, ServerConfigRepository(settings).getSlideshowConfig())
        }
    }

    @Test
    fun failureWritingCredentialsClearingPreferencesOrInstallingLoaderRestoresPersistedAndLiveState() = runTest {
        var failRemoval = false
        val failingSettings = object : Settings by settings {
            override fun remove(key: String) {
                settings.remove(key)
                if (failRemoval && key == GRID_COLUMNS_KEY) error("Preference clear failed")
            }

            override fun putString(key: String, value: String) {
                settings.putString(key, value)
                if (key == API_KEY_KEY && value == "fail") error("Credential write failed")
            }
        }
        val repository = ServerConfigRepository(failingSettings)
        repository.replaceSession("https://old.example", "old-key")
        seedPreferences(repository)
        val originalKeys = settings.keys.toSet()
        val replace = action(repository = repository, rotate = { save -> save(); error("Install failed") })
        for ((key, failure) in listOf("fail" to "Credential write failed", "remove" to "Preference clear failed",
            "new-key" to "Install failed")) {
            failRemoval = key == "remove"
            assertEquals(failure, replace("https://new.example", key).exceptionOrNull()?.message)
            assertEquals(originalKeys, settings.keys)
            for (restored in listOf(repository, ServerConfigRepository(settings))) {
                assertEquals("https://old.example", restored.getServerUrl())
                assertEquals("old-key", restored.getApiKey())
                assertEquals("DAY", restored.observeTimelineGroupSize().value)
                assertEquals(savedView, restored.observeViewConfig().value)
                assertEquals(9, restored.getGridColumns())
                RowHeightScope.entries.forEach { assertEquals(123f, restored.getTargetRowHeight(it)) }
                assertEquals(slideshow, restored.getSlideshowConfig())
            }
            assertEquals(99f, settings.getFloatOrNull(LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY))
            assertEquals("old-value", settings.getStringOrNull("legacy"))
            assertEquals(0L, session.ownerEpochSnapshot())
        }
    }

    @Test
    fun failedThirdViewPreferenceWriteRestoresLiveAndReopenedConfig() {
        config.setViewConfig(savedView)
        settings.remove(VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY)
        val previousKeys = settings.keys.toSet()
        val failure = IllegalStateException("View preference write failed")
        val failingSettings = object : Settings by settings {
            override fun putBoolean(key: String, value: Boolean) {
                settings.putBoolean(key, value)
                if (key == VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY && !value) throw failure
            }
        }
        val repository = ServerConfigRepository(failingSettings)
        val draft = ViewConfig(
            mosaicEnabled = true,
            mosaicFamilies = setOf(MosaicTemplateFamily.FOUR_TILE),
            cacheMosaicResults = false,
            disableZoomWhenMosaicEnabled = false,
            mosaicColumnCount = 3
        )

        assertSame(failure, assertFailsWith<IllegalStateException> { repository.setViewConfig(draft) })
        assertEquals(savedView, repository.observeViewConfig().value)
        assertEquals(savedView, ServerConfigRepository(settings).getViewConfig())
        assertEquals(previousKeys, settings.keys)
    }

    @Test
    fun overlappingFailedSaveCannotRollBackTheAcceptedViewConfig() = runTest {
        config.setViewConfig(savedView)
        val firstAtThirdWrite = CompletableDeferred<Unit>()
        val releaseFailure = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val failure = IllegalStateException("Concurrent view preference write failed")
        val hookedSettings = object : Settings by settings {
            override fun putBoolean(key: String, value: Boolean) {
                settings.putBoolean(key, value)
                if (key == VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY && !value) {
                    firstAtThirdWrite.complete(Unit)
                    runBlocking { releaseFailure.await() }
                    throw failure
                }
            }
        }
        val repository = ServerConfigRepository(hookedSettings)
        val rejected = savedView.copy(disableZoomWhenMosaicEnabled = false, cacheMosaicResults = false)
        val accepted = ViewConfig(mosaicFamilies = setOf(MosaicTemplateFamily.FOUR_TILE), mosaicColumnCount = 3)
        val first = async(Dispatchers.IO) {
            assertFailsWith<IllegalStateException> { repository.setViewConfig(rejected) }
        }
        val second = async(Dispatchers.IO) {
            firstAtThirdWrite.await()
            secondStarted.complete(Unit)
            repository.setViewConfig(accepted)
        }
        val savedBeforeRollback = try {
            secondStarted.await()
            // Use real time while the first synchronous Settings call is held on its own thread.
            withContext(Dispatchers.IO) { withTimeoutOrNull(250) { second.await() } != null }
        } finally {
            releaseFailure.complete(Unit)
        }
        assertSame(failure, first.await())
        second.await()
        assertEquals(accepted, repository.observeViewConfig().value)
        assertEquals(accepted, ServerConfigRepository(settings).getViewConfig())
        assertFalse(savedBeforeRollback)
    }

    @Test
    fun replacementRollbackPreservesAViewSaveAcceptedDuringLoaderInstallation() = runTest {
        config.replaceSession("https://old.example", "old-key")
        config.setViewConfig(savedView)
        val accepted = ViewConfig(cacheMosaicResults = false)
        val replace = action(rotate = { save ->
            save()
            config.setViewConfig(accepted)
            error("Install failed")
        })

        assertEquals("Install failed", replace("https://new.example", "new-key").exceptionOrNull()?.message)
        for (repository in listOf(config, ServerConfigRepository(settings))) {
            assertEquals("old-key", repository.getApiKey())
            assertEquals(accepted, repository.getViewConfig())
        }
    }

    @Test
    fun clearFailurePreservesCredentialsAndCancellationPropagates() = runTest {
        config.replaceSession("https://old.example", "old-key")
        assertTrue(action(clear = { error("Clear failed") })("https://new.example", "key").isFailure)
        assertFailsWith<CancellationException> {
            action(clear = { throw CancellationException() })("https://new.example", "key")
        }
        assertEquals("https://old.example", config.getServerUrl())
        assertEquals("old-key", config.getApiKey())
    }

    private fun seedPreferences(repository: ServerConfigRepository) {
        repository.setTimelineGroupSize("DAY")
        repository.setViewConfig(savedView)
        repository.setGridColumns(9)
        RowHeightScope.entries.forEach { repository.setTargetRowHeight(it, 123f) }
        settings.putFloat(LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY, 99f)
        settings.putString("legacy", "old-value")
        repository.setSlideshowConfig(slideshow)
    }

    private fun action(
        repository: ServerConfigRepository = config,
        rotate: suspend (suspend () -> Unit) -> Unit = { it() },
        clear: suspend () -> Unit = {}
    ) = ReplaceServerSessionAction(repository, session, object : ServerScopedImageCache {
        override suspend fun rotateAndClearAround(block: suspend () -> Unit) = rotate(block)
    }, ServerScopedStateClearer(listOf(clear)))
}
