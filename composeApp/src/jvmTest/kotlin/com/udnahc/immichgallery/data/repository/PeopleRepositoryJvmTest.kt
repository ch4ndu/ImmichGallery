package com.udnahc.immichgallery.data.repository

import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.MIGRATION_1_2
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.PersonAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.PersonEntity
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.usecase.people.GetPeopleUseCase
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.screen.people.PeopleViewModel
import com.udnahc.immichgallery.ui.util.PlatformSyncActivityNotifier
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class PeopleRepositoryJvmTest {
    @Test
    fun removedPersonCannotBeRestoredByAPageOrFullRefreshEvenAfterReAdd() = runTest {
        for (fullRefresh in listOf(false, true)) {
            val resolving = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var listed = emptyList<String>()
            val engine = MockEngine { request ->
                val body = when (request.url.encodedPath) {
                    "/api/people" -> peoplePage(listed, listed.size, 0, false)
                    "/api/search/metadata" -> """{"assets":{"items":[{
                        "id":"late","isEdited":true,"exifInfo":{"exifImageWidth":400,"exifImageHeight":200}
                    }]}}"""
                    "/api/assets/late/edits" -> {
                        resolving.complete(Unit)
                        release.await()
                        """{"edits":[]}"""
                    }
                    else -> error("Unexpected request")
                }
                respond(body, headers = jsonHeaders)
            }
            withRepository(engine) {
                seedPeople("removed")
                seedPersonRefs("removed", listOf("cached" to 0))
                val pending = async {
                    if (fullRefresh) repository.syncAllPersonAssets("removed")
                    else repository.syncPersonAssetsPage("removed", 1)
                }
                resolving.await()
                try {
                    repository.syncPeople().getOrThrow()
                    if (fullRefresh) {
                        listed = listOf("removed")
                        repository.syncPeople().getOrThrow()
                    }
                } finally {
                    release.complete(Unit)
                }
                assertFailsWith<CancellationException> { pending.await() }
                assertNull(repository.getPersonDetailLastSyncedAt("removed"))
                assertTrue(database.personDao().getPersonAssetRefOrders("removed").isEmpty())
                assertTrue(database.assetDao().getAssetsByIds(listOf("cached", "late")).isEmpty())
            }
        }
    }

    @Test
    fun peopleRefreshKeepsRequestsForRetainedAndDirectlyLinkedPeople() = runTest {
        val fetching = AtomicInteger()
        val bothStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/people" -> peoplePage(listOf("retained"), 1, 0)
                "/api/search/metadata" -> {
                    if (fetching.incrementAndGet() == 2) bothStarted.complete(Unit)
                    release.await()
                    searchPage(listOf("photo" to "IMAGE"))
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedPeople("removed", "retained")
            val pending = listOf("retained", "direct").associateWith { id ->
                async { repository.syncPersonAssetsPage(id, 1) }
            }
            bothStarted.await()
            try {
                repository.syncPeople().getOrThrow()
            } finally {
                release.complete(Unit)
            }
            for ((id, result) in pending) {
                result.await().getOrThrow()
                assertEquals(listOf("photo"), repository.getPersonAssets(id).map { it.id })
            }
        }
    }

    @Test
    fun logoutCancelsOpenPersonAndQueuedPeopleRefresh() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val fetchingDetail = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/people" -> {
                    requests.incrementAndGet()
                    fetching.complete(Unit)
                    peoplePage(listOf("stale"), 1, 0)
                }
                "/api/search/metadata" -> {
                    fetchingDetail.complete(Unit)
                    searchPage(listOf("old-session" to "IMAGE"))
                }
                else -> error("Unexpected request")
            }
            release.await()
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            val first = async { repository.syncPeople() }
            val detail = async { repository.syncPersonAssetsPage("stale", 1) }
            fetching.await()
            fetchingDetail.await()
            val queued = async(start = CoroutineStart.UNDISPATCHED) { repository.syncPeople() }
            try {
                collectionLogout(session, config, repository::clearCacheForSessionMutation)().getOrThrow()
            } finally {
                release.complete(Unit)
            }
            assertFailsWith<CancellationException> { first.await() }
            assertFailsWith<CancellationException> { queued.await() }
            assertFailsWith<CancellationException> { detail.await() }
            assertEquals(1, requests.get())
            assertNull(repository.getPersonDetailLastSyncedAt("stale"))
            assertTrue(repository.getPersonAssets("stale").isEmpty())
            assertTrue(database.personDao().getPersonIds().isEmpty())
            assertEquals(0, session.registeredJobCount())
        }
    }

    @Test
    fun removedPersonPrunesItsUnreferencedMetadata() = runTest {
        val engine = MockEngine {
            respond(peoplePage(ids = emptyList(), total = 0, hidden = 0, hasNextPage = false), headers = jsonHeaders)
        }
        withRepository(engine) {
            seedPeople("old-person")
            seedPersonRefs("old-person", listOf("old-asset" to 0))

            repository.syncPeople().getOrThrow()

            assertTrue(database.personDao().getPersonAssetRefOrders("old-person").isEmpty())
            assertTrue(database.assetDao().getAssetsByIds(listOf("old-asset")).isEmpty())
        }
    }

    @Test
    fun peopleSyncFollowsOmittedFlagUntilTotalAndKeepsHiddenRows() = runTest {
        val requestedPages = mutableListOf<Int>()
        val engine = MockEngine { request ->
            val page = request.url.parameters["page"]?.toInt()
            requestedPages += checkNotNull(page)
            val body = when (page) {
                1 -> peoplePage(
                    ids = (1..500).map { "person-$it" },
                    total = 501,
                    hidden = 1
                )
                2 -> peoplePage(
                    ids = listOf("person-501"),
                    total = 501,
                    hidden = 1,
                    hiddenIds = setOf("person-501")
                )
                else -> error("Unexpected people page $page")
            }
            respond(body, headers = jsonHeaders)
        }

        withRepository(engine) {
            val result = repository.syncPeople()

            assertTrue(result.isSuccess)
            assertEquals(listOf(1, 2), requestedPages)
            assertEquals(501, database.personDao().getPersonIds().size)
            assertEquals(500, database.personDao().getPeopleCount())
        }
    }

    @Test
    fun peopleSyncAcceptsExplicitTrueThenSatisfiedFalse() = runTest {
        val requestedPages = mutableListOf<Int>()
        val bodies = ArrayDeque(
            listOf(
                peoplePage(ids = listOf("person-1"), total = 2, hidden = 0, hasNextPage = true),
                peoplePage(ids = listOf("person-2"), total = 2, hidden = 0, hasNextPage = false)
            )
        )
        val engine = MockEngine { request ->
            requestedPages += checkNotNull(request.url.parameters["page"]?.toInt())
            respond(bodies.removeFirst(), headers = jsonHeaders)
        }

        withRepository(engine) {
            val result = repository.syncPeople()

            assertTrue(result.isSuccess)
            assertEquals(listOf(1, 2), requestedPages)
            assertEquals(listOf("person-1", "person-2"), database.personDao().getPersonIds())
        }
    }

    @Test
    fun peopleSyncAcceptsFilteredTerminalPageBelowTotalIncludingEmpty() = runTest {
        val bodies = ArrayDeque(
            listOf(
                peoplePage(ids = listOf("new-person"), total = 2, hidden = 0, hasNextPage = false),
                peoplePage(ids = emptyList(), total = 2, hidden = 0, hasNextPage = false)
            )
        )
        val engine = MockEngine { request ->
            assertEquals("1", request.url.parameters["page"])
            respond(bodies.removeFirst(), headers = jsonHeaders)
        }

        withRepository(engine) {
            seedPeople("old-person")
            seedPersonRefs("old-person", listOf("old-asset" to 0))

            repository.syncPeople().getOrThrow()
            assertEquals(listOf("new-person"), repository.observePeople().first().map { it.id })
            assertTrue(database.personDao().getPersonAssetRefOrders("old-person").isEmpty())

            repository.syncPeople().getOrThrow()
            assertTrue(repository.observePeople().first().isEmpty())
        }
    }

    @Test
    fun peopleSyncDuplicateOnlyContinuationPreservesCachedPeopleAndRefs() = runTest {
        val bodies = ArrayDeque(
            listOf(
                peoplePage(ids = listOf("new-person"), total = 2, hidden = 0, hasNextPage = true),
                peoplePage(ids = listOf("new-person"), total = 2, hidden = 0, hasNextPage = false)
            )
        )
        val engine = MockEngine {
            respond(bodies.removeFirst(), headers = jsonHeaders)
        }

        withRepository(engine) {
            seedPeople("old-person")
            seedPersonRefs("old-person", listOf("old-asset" to 0))

            val result = repository.syncPeople()

            assertTrue(result.isFailure)
            assertIs<PeoplePaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(listOf("old-person"), database.personDao().getPersonIds())
            assertEquals(
                listOf("old-asset" to 0),
                database.personDao().getPersonAssetRefOrders("old-person").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun incompleteOrOverCountPeoplePagesPreserveCachedPeopleAndRefs() = runTest {
        val bodies = ArrayDeque(
            listOf(
                peoplePage(ids = listOf("new-person"), total = 2, hidden = 0),
                peoplePage(ids = emptyList(), total = 2, hidden = 0),
                peoplePage(ids = listOf("new-person"), total = 0, hidden = 0, hasNextPage = false)
            )
        )
        val engine = MockEngine {
            respond(bodies.removeFirst(), headers = jsonHeaders)
        }

        withRepository(engine) {
            seedPeople("old-person")
            seedPersonRefs("old-person", listOf("old-asset" to 0))

            repeat(2) {
                val result = repository.syncPeople()

                assertIs<PeoplePaginationCompatibilityException>(result.exceptionOrNull())
                assertEquals(listOf("old-person"), database.personDao().getPersonIds())
                assertEquals(
                    listOf("old-asset"),
                    repository.getPersonAssets("old-person").map { it.id }
                )
            }
        }
    }

    @Test
    fun personPageSelfHealsCompactRefsWithoutReportingContentChange() = runTest {
        val engine = personAssetEngine(
            searchPage(
                items = listOf(
                    "image-1" to "IMAGE",
                    "audio-1" to "AUDIO",
                    "video-1" to "VIDEO"
                )
            )
        )

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("image-1" to 0, "video-1" to 1))

            val result = repository.syncPersonAssetsPage("person-1", page = 1, size = 4).getOrThrow()

            assertEquals(false, result.changed)
            assertEquals(null, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "video-1" to 2),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun personPageForwardJumpClearsSkippedRawRefRange() = runTest {
        val engine = personAssetEngine(
            searchPage(
                items = listOf("image-1" to "IMAGE", "image-2" to "IMAGE"),
                nextPage = "3"
            )
        )

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs(
                "person-1",
                listOf(
                    "image-1" to 0,
                    "image-2" to 1,
                    "skipped-first" to 2,
                    "skipped-last" to 3,
                    "page-3" to 4
                )
            )

            val result = repository.syncPersonAssetsPage("person-1", page = 1, size = 2).getOrThrow()

            assertEquals(true, result.changed)
            assertEquals(3, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "image-2" to 1, "page-3" to 4),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
            assertTrue(database.assetDao().getAssetsByIds(listOf("skipped-first", "skipped-last")).isEmpty())
            assertEquals(1, database.assetDao().getAssetsByIds(listOf("page-3")).size)
        }
    }

    @Test
    fun personPageRejectsOverflowingForwardTokenAndPreservesCachedRefs() = runTest {
        val engine = personAssetEngine(
            searchPage(items = listOf("new-asset" to "IMAGE"), nextPage = "8589936")
        )

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("old-asset" to 0))

            val result = repository.syncPersonAssetsPage("person-1", page = 1, size = 250)

            assertTrue(result.isFailure)
            assertIs<PeoplePaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(
                listOf("old-asset" to 0),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun personFullRefreshAcceptsForwardTerminalPageSequence() = runTest {
        val engine = personAssetEngine(
            searchPage(items = listOf("image-1" to "IMAGE"), nextPage = "3"),
            searchPage(items = listOf("video-1" to "VIDEO"))
        )

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("old-asset" to 0))

            val result = repository.syncAllPersonAssets("person-1").getOrThrow()

            assertEquals(true, result.changed)
            assertEquals(null, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "video-1" to 500),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
            assertTrue(database.assetDao().getAssetsByIds(listOf("old-asset")).isEmpty())
        }
    }

    @Test
    fun personFullRefreshRejectsCycleAndPreservesCachedRefs() = runTest {
        val engine = personAssetEngine(
            searchPage(items = listOf("new-1" to "IMAGE"), nextPage = "2"),
            searchPage(items = listOf("new-2" to "IMAGE"), nextPage = "1")
        )

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("old-asset" to 0))

            val result = repository.syncAllPersonAssets("person-1")

            assertTrue(result.isFailure)
            assertIs<PeoplePaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(
                listOf("old-asset" to 0),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun personFullRefreshRejectsOverflowingForwardTokenBeforeNextSearch() = runTest {
        var metadataRequests = 0
        val engine = MockEngine { request ->
            metadataRequests++
            respond(
                searchPage(items = listOf("new-asset" to "IMAGE"), nextPage = "8589936"),
                headers = jsonHeaders
            )
        }

        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("old-asset" to 0))

            val result = repository.syncAllPersonAssets("person-1")

            assertTrue(result.isFailure)
            assertIs<PeoplePaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(1, metadataRequests)
            assertEquals(
                listOf("old-asset" to 0),
                database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun personPageRotatesOnlyCompletePositiveOrientedExifPairs() = runTest {
        val body = """{"assets":{"items":[
            {"id":"exif","isEdited":true,"exifInfo":{"exifImageWidth":400,"exifImageHeight":200}},
            {"id":"tag","isEdited":true,"exifInfo":{"exifImageWidth":400,"exifImageHeight":200,"orientation":"6"}},
            {"id":"both","isEdited":true,"width":400,"height":200,"exifInfo":{"exifImageWidth":400,"exifImageHeight":200,"orientation":"90"}},
            {"id":"top","isEdited":true,"width":200,"height":400},
            {"id":"zero","isEdited":true,"width":200,"height":400,"exifInfo":{"exifImageWidth":0,"exifImageHeight":200}},
            {"id":"partial","isEdited":true,"width":200,"height":400,"exifInfo":{"exifImageWidth":400}}
        ]}}"""
        val engine = MockEngine { request ->
            respond(when (request.url.encodedPath) {
                "/api/search/metadata" -> body
                "/api/assets/exif/edits", "/api/assets/tag/edits", "/api/assets/both/edits" ->
                    """{"edits":[{"action":"rotate","parameters":{"angle":90}}]}"""
                else -> error("Unexpected person edit request")
            }, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedPeople("person-1")
            repository.syncPersonAssetsPage("person-1", 1).getOrThrow()
            val rows = database.personDao().getPersonAssets("person-1")
            assertEquals(listOf(0.5f, 2f, 2f, 0.5f, 0.5f, 0.5f), rows.map { it.aspectRatio })
            assertEquals(listOf(true, true, true, false, false, false), rows.map { it.editsResolved })
        }
    }

    @Test
    fun legacyResolvedPersonAspectIsCorrectedOnceAndReusedOnTheNextRefresh() = runTest {
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/search/metadata" -> """{"assets":{"items":[{
                    "id":"edited","isEdited":true,"width":200,"height":400,
                    "exifInfo":{"exifImageWidth":400,"exifImageHeight":200}
                }]}}"""
                "/api/assets/edited/edits" -> {
                    editRequests++
                    """{"edits":[{"action":"rotate","parameters":{"angle":90}}]}"""
                }
                else -> error("Unexpected person request ${request.url}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("edited" to 0))
            val legacy = assetEntity("edited").copy(isEdited = true, editsResolved = true, aspectRatio = 2f)
            database.assetDao().upsertAssets(listOf(legacy))
            val metadata = database.syncMetadataDao()
            assertEquals(null, metadata.getLastSyncedAt(EDITS_RESOLUTION_VERSION_SCOPE))

            assertTrue(repository.syncAllPersonAssets("person-1").getOrThrow().changed)
            val corrected = legacy.copy(aspectRatio = 0.5f)
            assertEquals(listOf(corrected), database.personDao().getPersonAssets("person-1"))
            assertEquals(2L, metadata.getLastSyncedAt(EDITS_RESOLUTION_VERSION_SCOPE))
            assertEquals(1, editRequests)

            database.rejectDetailRefWrites("person_asset_refs")
            assertEquals(false, repository.syncPersonAssetsPage("person-1", page = 1).getOrThrow().changed)
            assertEquals(listOf(corrected), database.personDao().getPersonAssets("person-1"))
            assertEquals(1, editRequests)

            val refreshes = listOf<suspend () -> Boolean>(
                { repository.syncPersonAssetsPage("person-1", page = 1).getOrThrow().changed },
                { repository.syncAllPersonAssets("person-1").getOrThrow().changed }
            )
            for (refresh in refreshes) {
                database.assetDao().upsertAssets(listOf(corrected.copy(editsResolved = false)))
                val requestsBefore = editRequests
                assertEquals(false, refresh())
                assertEquals(listOf(corrected), database.personDao().getPersonAssets("person-1"))
                assertEquals(false, refresh())
                assertEquals(requestsBefore + 1, editRequests)
            }
        }
    }

    @Test
    fun personPageComparesAgainstSharedMetadataCommittedDuringFetch() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val engine = MockEngine {
            fetching.complete(Unit)
            resume.await()
            respond(searchPage(listOf("image" to "IMAGE")), headers = jsonHeaders)
        }
        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("image" to 0))
            val pending = async { repository.syncPersonAssetsPage("person-1", 1).getOrThrow() }
            fetching.await()
            try {
                database.assetDao().upsertAssetsRefreshingTimelineSnapshots(
                    listOf(assetEntity("image").copy(aspectRatio = 3f))
                )
            } finally {
                resume.complete(Unit)
            }
            assertTrue(pending.await().changed)
            assertEquals(1f, database.personDao().getPersonAssets("person-1").single().aspectRatio)
        }
    }

    @Test
    fun removedPeopleClearOwnerCachesAndFreshnessInBoundedBatches() = runTest {
        val batches = mutableListOf<List<String>>()
        val ids = List(501) { "person-$it" }
        val engine = MockEngine {
            respond(peoplePage(emptyList(), 0, 0, false), headers = jsonHeaders)
        }
        withRepository(engine, batches) {
            seedPeople(*ids.toTypedArray())
            seedRemovedOwnerRows(database, "PERSON", "person:", ids)

            repository.syncPeople().getOrThrow()

            assertEquals(listOf(500, 1), batches.map { it.size })
            assertEquals(ids.toSet(), batches.flatten().toSet())
            assertRemovedOwnerRowsCleared(database, "PERSON", "person:", ids)
        }
    }

    @Test
    fun malformedPersonPagesKeepCachedMembershipButExplicitEmptyClearsIt() = runTest {
        val engine = personAssetEngine(
            """{"assets":{}}""",
            searchPage(listOf("partial" to "IMAGE"), nextPage = "2"),
            """{"assets":{"items":null}}""",
            searchPage(emptyList())
        )
        withRepository(engine) {
            seedPeople("person-1")
            seedPersonRefs("person-1", listOf("cached" to 0))
            val before = repository.getPersonAssets("person-1")
            val freshness = PeopleRepository.SYNC_SCOPE_PERSON_PREFIX + "person-1"
            database.syncMetadataDao().upsert(SyncMetadataEntity(freshness, 123))

            assertTrue(repository.syncPersonAssetsPage("person-1", page = 1).isFailure)
            assertEquals(before, repository.getPersonAssets("person-1"))
            assertTrue(repository.syncAllPersonAssets("person-1").isFailure)
            assertEquals(before, repository.getPersonAssets("person-1"))
            assertEquals(123L, repository.getPersonDetailLastSyncedAt("person-1"))
            assertTrue(database.assetDao().getAssetsByIds(listOf("partial")).isEmpty())

            assertTrue(repository.syncAllPersonAssets("person-1").getOrThrow().changed)
            assertTrue(repository.getPersonAssets("person-1").isEmpty())
        }
    }

    @Test
    fun failedLogoutClearsPeopleBuildStateAndShellRefreshRetries() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val releaseHeldResponse = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val engine = MockEngine { request ->
            assertEquals("/api/people", request.url.encodedPath)
            if (requests.incrementAndGet() == 1) {
                fetching.complete(Unit)
                releaseHeldResponse.await()
            }
            respond(peoplePage(ids = listOf("retried"), total = 1, hidden = 0), headers = jsonHeaders)
        }
        withRepository(engine) {
            val tracker = SyncActivityTracker(object : PlatformSyncActivityNotifier {
                override fun onActiveSyncCountChanged(activeCount: Int) = Unit
            })
            val viewModel = PeopleViewModel(GetPeopleUseCase(repository), tracker)
            try {
                fetching.await()
                assertTrue(viewModel.state.value.isBuilding)
                val ownerEpoch = session.ownerEpochSnapshot()
                val logout = collectionLogout(session, config) { error("Cache clear failed") }
                assertTrue(logout().isFailure)

                val cancelled = viewModel.state.value
                assertFalse(cancelled.isBuilding)
                assertFalse(cancelled.isSyncing)
                assertNull(cancelled.error)
                assertNull(cancelled.bannerError)
                assertEquals(0, tracker.activeCount.value)
                assertEquals(0, session.registeredJobCount())
                assertEquals(ownerEpoch, session.ownerEpochSnapshot())

                viewModel.refreshAll()
                viewModel.state.first { it.people.map { person -> person.id } == listOf("retried") && !it.isBuilding }
                tracker.activeCount.first { it == 0 }
                assertEquals(2, requests.get())
            } finally {
                releaseHeldResponse.complete(Unit)
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    private suspend fun withRepository(
        engine: MockEngine,
        ownerClearBatches: MutableList<List<String>>? = null,
        block: suspend RepositoryHarness.() -> Unit
    ) {
        val tempDir = Files.createTempDirectory("immichgallery-people-test").toFile()
        val database = Room.databaseBuilder<AppDatabase>(
            name = File(tempDir, "test.db").absolutePath
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(MIGRATION_1_2)
            .build()
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "test-key")
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, config)
        val session = SessionStateRepository()
        val repository = PeopleRepository(
            database = database,
            apiService = service,
            personDao = database.personDao(),
            assetDao = database.assetDao(),
            syncMetadataDao = database.syncMetadataDao(),
            serverConfigRepository = config,
            editsEnricher = AssetEditsEnricher(service),
            detailMosaicCacheDao = database.detailMosaicCacheDao().recordOwnerClearBatches(ownerClearBatches),
            sessionStateRepository = session
        )
        try {
            RepositoryHarness(database, repository, client, tempDir, session, config).block()
        } finally {
            client.close()
            database.close()
            tempDir.deleteRecursively()
        }
    }

    private data class RepositoryHarness(
        val database: AppDatabase,
        val repository: PeopleRepository,
        val client: HttpClient,
        val tempDir: File,
        val session: SessionStateRepository,
        val config: ServerConfigRepository
    )

    private suspend fun RepositoryHarness.seedPeople(vararg ids: String) {
        database.personDao().upsertPeople(
            ids.mapIndexed { index, id ->
                PersonEntity(id = id, name = id, isHidden = false, sortOrder = index)
            }
        )
    }

    private suspend fun RepositoryHarness.seedPersonRefs(
        personId: String,
        refs: List<Pair<String, Int>>
    ) {
        database.assetDao().upsertAssets(refs.map { (assetId, _) -> assetEntity(assetId) })
        database.personDao().replacePersonRefs(
            personId,
            refs.map { (assetId, sortOrder) -> PersonAssetCrossRef(personId, assetId, sortOrder) }
        )
    }

    private fun personAssetEngine(vararg bodies: String): MockEngine {
        val responses = ArrayDeque(bodies.toList())
        return MockEngine {
            respond(responses.removeFirst(), headers = jsonHeaders)
        }
    }

    private fun peoplePage(
        ids: List<String>,
        total: Int,
        hidden: Int,
        hasNextPage: Boolean? = null,
        hiddenIds: Set<String> = emptySet()
    ): String {
        val people = ids.joinToString(",") { id ->
            """{"id":"$id","name":"$id","isHidden":${id in hiddenIds}}"""
        }
        val flag = hasNextPage?.let { ""","hasNextPage":$it""" }.orEmpty()
        return """{"people":[$people],"total":$total,"hidden":$hidden$flag}"""
    }

    private fun searchPage(
        items: List<Pair<String, String>>,
        nextPage: String? = null
    ): String {
        val assets = items.joinToString(",") { (id, type) ->
            """{"id":"$id","type":"$type"}"""
        }
        val token = nextPage?.let { ""","nextPage":"$it"""" }.orEmpty()
        return """{"assets":{"items":[$assets]$token}}"""
    }

    private fun assetEntity(id: String): AssetEntity =
        AssetEntity(
            id = id,
            type = if (id.startsWith("video")) "VIDEO" else "IMAGE",
            fileName = "",
            createdAt = "",
            isFavorite = false,
            stackCount = 0,
            aspectRatio = 1f
        )

    private companion object {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    }
}
