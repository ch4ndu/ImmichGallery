package com.udnahc.immichgallery.data.repository

import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.MIGRATION_1_2
import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.local.dao.DetailMosaicCacheDao
import com.udnahc.immichgallery.data.local.dao.TIMELINE_MONTH_SCOPE_PREFIX
import com.udnahc.immichgallery.data.local.entity.AlbumAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.AlbumEntity
import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.PersonAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.ImmichPaginationCompatibilityException
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.action.auth.ClearServerConfigAction
import com.udnahc.immichgallery.domain.action.auth.ServerScopedImageCache
import com.udnahc.immichgallery.domain.action.auth.ServerScopedStateClearer
import com.udnahc.immichgallery.domain.model.timelineAssetForDate
import com.udnahc.immichgallery.domain.model.timelineDaySections
import com.udnahc.immichgallery.domain.usecase.album.GetAlbumsUseCase
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.screen.album.AlbumListViewModel
import com.udnahc.immichgallery.ui.util.PlatformSyncActivityNotifier
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

class AlbumRepositoryJvmTest {
    @Test
    fun timelineRevalidatesAlbumOnlyEditsAndKeepsAnUnchangedRefreshStable() = runTest {
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(listOf("edited", "plain"))
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            database.timelineDao().upsertBuckets(listOf(TimelineBucketEntity("2026-01", "", 2, 0)))
            seedAlbumRefs("album-1", listOf("edited" to 0, "plain" to 1))
            database.assetDao().upsertAssets(listOf(
                assetEntity("edited").copy(fileName = "edited.jpg", isEdited = true, editsResolved = true, aspectRatio = 0.75f),
                assetEntity("plain").copy(fileName = "plain.jpg")
            ))

            assertTrue(timelineRepository.syncBucketAssets("2026-01").getOrThrow().changed)
            val assets = database.assetDao().getTimelineAssets("2026-01")
            assertEquals(listOf("edited.jpg", "plain.jpg"), assets.map { it.fileName })
            assertTrue(assets.first().isEdited)
            assertTrue(assets.first().editsResolved)
            assertEquals(0.5f, assets.first().aspectRatio)
            assertEquals(false, timelineRepository.syncBucketAssets("2026-01").getOrThrow().changed)
            assertEquals(2, detailRequests)
            assertEquals(2, editRequests)
        }
    }

    @Test
    fun timelineClearsKnownEditOnlyAfterAuthoritativeDetailResponse() = runTest {
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(listOf("edited"))
                "/api/assets/edited" -> assetDetail("edited", isEdited = false)
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()

            assertTrue(timelineRepository.syncBucketAssets("2026-01").getOrThrow().changed)

            val asset = database.assetDao().getTimelineAssets("2026-01").single()
            assertEquals(false, asset.isEdited)
            assertEquals(false, asset.editsResolved)
            assertEquals(2f, asset.aspectRatio)
            assertEquals("edited.jpg", asset.fileName)
        }
    }

    @Test
    fun timelineFailedEditRefreshPreservesEntireVerifiedBucket() = runTest {
        val timeBucket = "2026-01"
        var ids = listOf("edited")
        var edits: String? = croppedEdits
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(ids)
                "/api/assets/edited" -> assetDetail("edited", isEdited = true)
                "/api/assets/edited/edits" -> edits
                    ?: return@MockEngine respond("{}", status = HttpStatusCode.ServiceUnavailable, headers = jsonHeaders)
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            timelineRepository.syncBucketAssets(timeBucket).getOrThrow()
            val before = timelineRepository.getBucketSnapshot(timeBucket)
            assertEquals(1, before.expectedCount)
            assertEquals("edited", before.assets.single().id)
            assertEquals(0.5f, before.assets.single().aspectRatio)
            val exactAsset = database.assetDao().getAssetsByIds(listOf("edited")).single()
            assertTrue(exactAsset.editsResolved)
            val storedSnapshot = database.timelineDao().getAllBucketSnapshots().single()

            val monthScope = TIMELINE_MONTH_SCOPE_PREFIX + timeBucket
            val lastVerifiedAt = 123L
            val syncMetadata = database.syncMetadataDao()
            // A fixed old marker detects accidental refreshes even within the same clock tick.
            syncMetadata.upsert(SyncMetadataEntity(monthScope, lastVerifiedAt))
            ids = listOf("new", "edited")
            val failures = listOf(
                "unavailable edits" to null,
                "crop missing height" to """{"edits":[{"action":"crop","parameters":{"x":0,"y":0,"width":100}}]}""",
                "crop with zero width" to """{"edits":[{"action":"crop","parameters":{"x":0,"y":0,"width":0,"height":200}}]}""",
                "missing edits member" to "{}"
            )
            for ((failure, body) in failures) {
                edits = body
                assertTrue(timelineRepository.syncBucketAssets(timeBucket).isFailure, failure)
                assertEquals(before, timelineRepository.getBucketSnapshot(timeBucket), failure)
                assertEquals(listOf(exactAsset), database.assetDao().getAssetsByIds(listOf("edited", "new")), failure)
                assertEquals(listOf(storedSnapshot), database.timelineDao().getAllBucketSnapshots(), failure)
                assertEquals(lastVerifiedAt, syncMetadata.getLastSyncedAt(monthScope), failure)
            }

            edits = """{"edits":[]}"""
            assertTrue(timelineRepository.syncBucketAssets(timeBucket).getOrThrow().changed)
            val after = timelineRepository.getBucketSnapshot(timeBucket)
            assertEquals(2, after.expectedCount)
            assertEquals(ids, after.assets.map { it.id })
            assertEquals(2f, after.assets.last().aspectRatio)
            assertTrue(database.assetDao().getAssetsByIds(listOf("edited")).single().editsResolved)
            assertTrue(checkNotNull(syncMetadata.getLastSyncedAt(monthScope)) > lastVerifiedAt)
        }
    }

    @Test
    fun timelineMoveFromRemovedBucketRevalidatesKnownEditInDestination() = runTest {
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"2026-02","count":1}]"""
                "/api/timeline/bucket" -> {
                    assertEquals("2026-02", request.url.parameters["timeBucket"])
                    timelineBucket(listOf("edited"))
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))

            val metadata = timelineRepository.syncBuckets().getOrThrow()
            assertEquals(setOf("2026-01"), metadata.removedBucketIds)
            assertTrue(database.assetDao().getTimelineAssets("2026-01").isEmpty())
            assertTrue(timelineRepository.syncBucketAssets("2026-02").getOrThrow().changed)

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertTrue(asset.editsResolved)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineMoveFromRetainedBucketRevalidatesAfterSourceRefreshCommits() = runTest {
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" ->
                    """[{"timeBucket":"2026-02","count":1},{"timeBucket":"2026-01","count":1}]"""
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-01" -> timelineBucket(listOf("remaining"))
                    "2026-02" -> timelineBucket(listOf("edited"))
                    else -> error("Unexpected bucket ${request.url}")
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.assetDao().upsertAssets(listOf(assetEntity("remaining")))
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 2, 0)))
            database.timelineDao().upsertTimelineRefs(listOf(TimelineAssetCrossRef("2026-01", "remaining", 1)))

            val metadata = timelineRepository.syncBuckets().getOrThrow()
            assertTrue(metadata.removedBucketIds.isEmpty())
            assertTrue(timelineRepository.syncBucketAssets("2026-01").getOrThrow().changed)
            assertEquals(listOf("remaining"), database.assetDao().getTimelineAssets("2026-01").map { it.id })
            assertTrue(timelineRepository.syncBucketAssets("2026-02").getOrThrow().changed)

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertTrue(asset.editsResolved)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineMoveKeepsKnownMetadataAfterDestinationEditFailureForRetry() = runTest {
        var failEdits = true
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"2026-02","count":1}]"""
                "/api/timeline/bucket" -> timelineBucket(listOf("edited"))
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    if (failEdits) error("Unavailable destination edits")
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))

            timelineRepository.syncBuckets().getOrThrow()
            assertTrue(timelineRepository.syncBucketAssets("2026-02").isFailure)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
            assertTrue(database.assetDao().getTimelineAssets("2026-02").isEmpty())

            failEdits = false
            assertTrue(timelineRepository.syncBucketAssets("2026-02").getOrThrow().changed)

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertTrue(asset.editsResolved)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(2, detailRequests)
            assertEquals(2, editRequests)
        }
    }

    @Test
    fun timelineCachedListPassKeepsMetadataRemovedAfterItsMetadataRefresh() = runTest {
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"2026-01","count":1}]"""
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-01" -> timelineBucket(emptyList())
                    "2026-02" -> timelineBucket(listOf("edited"))
                    else -> error("Unexpected bucket ${request.url}")
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            val metadata = timelineRepository.syncBuckets().getOrThrow()
            timelineRepository.syncBucketAssets("2026-01").getOrThrow()
            assertTrue(database.assetDao().getAssetsByIds(listOf("edited")).isEmpty())

            val result = timelineRepository.syncAllBucketAssets(metadata.buckets).getOrThrow()
            assertTrue(result.failedBucketIds.isEmpty())
            database.timelineDao().upsertBuckets(listOf(TimelineBucketEntity("2026-02", "", 1, 1)))
            timelineRepository.syncBucketAssets("2026-02").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineMetadataRequestStartedBeforeRemovalCannotRetireItsEditKnowledge() = runTest {
        val delayedMetadataStarted = CompletableDeferred<Unit>()
        val releaseDelayedMetadata = CompletableDeferred<Unit>()
        var metadataRequests = 0
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> {
                    metadataRequests++
                    if (metadataRequests == 2) {
                        delayedMetadataStarted.complete(Unit)
                        releaseDelayedMetadata.await()
                    }
                    """[{"timeBucket":"2026-01","count":1}]"""
                }
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-01" -> timelineBucket(emptyList())
                    "2026-02" -> timelineBucket(listOf("edited"))
                    else -> error("Unexpected bucket ${request.url}")
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            timelineRepository.syncBuckets().getOrThrow()
            val delayedMetadata = async { timelineRepository.syncBuckets().getOrThrow() }
            delayedMetadataStarted.await()

            timelineRepository.syncBucketAssets("2026-01").getOrThrow()
            assertTrue(database.assetDao().getAssetsByIds(listOf("edited")).isEmpty())
            releaseDelayedMetadata.complete(Unit)
            val staleMetadata = delayedMetadata.await()
            assertEquals(listOf("2026-01"), staleMetadata.buckets.map { it.timeBucket })
            val result = timelineRepository.syncAllBucketAssets(staleMetadata.buckets).getOrThrow()
            assertTrue(result.failedBucketIds.isEmpty())
            database.timelineDao().upsertBuckets(listOf(TimelineBucketEntity("2026-02", "", 1, 1)))
            timelineRepository.syncBucketAssets("2026-02").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertTrue(asset.editsResolved)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineMetadataRefreshDuringFullPassPreventsStaleMetadataRetirement() = runTest {
        val fullPassStarted = CompletableDeferred<Unit>()
        val releaseFullPass = CompletableDeferred<Unit>()
        var metadataRequests = 0
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> {
                    metadataRequests++
                    if (metadataRequests <= 2) {
                        """[{"timeBucket":"2026-02","count":1}]"""
                    } else {
                        """[{"timeBucket":"2026-03","count":1}]"""
                    }
                }
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-02" -> {
                        fullPassStarted.complete(Unit)
                        releaseFullPass.await()
                        timelineBucket(emptyList())
                    }
                    "2026-03" -> timelineBucket(listOf("edited"))
                    else -> error("Unexpected bucket ${request.url}")
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))
            timelineRepository.syncBuckets().getOrThrow()
            // Certify the retained copy before the pass so only the concurrent metadata change saves it.
            val metadata = timelineRepository.syncBuckets().getOrThrow()
            val fullPass = async { timelineRepository.syncAllBucketAssets(metadata.buckets).getOrThrow() }
            fullPassStarted.await()

            val newer = timelineRepository.syncBuckets().getOrThrow()
            assertEquals(listOf("2026-03"), newer.buckets.map { it.timeBucket })
            releaseFullPass.complete(Unit)
            assertTrue(fullPass.await().failedBucketIds.isEmpty())
            timelineRepository.syncBucketAssets("2026-03").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-03").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelinePersistedAuthoritativeMetadataWinsOverRetainedEdit() = runTest {
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"2026-02","count":1}]"""
                "/api/timeline/bucket" -> timelineBucket(listOf("edited"))
                else -> error("Persisted unedited metadata must not request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))
            timelineRepository.syncBuckets().getOrThrow()
            database.assetDao().upsertAssets(listOf(
                assetEntity("edited").copy(fileName = "authoritative.jpg", aspectRatio = 2f)
            ))
            database.albumDao().replaceAlbumRefs("album-1", listOf(AlbumAssetCrossRef("album-1", "edited", 0)))

            timelineRepository.syncBucketAssets("2026-02").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("authoritative.jpg", asset.fileName)
            assertEquals(false, asset.isEdited)
            assertEquals(false, asset.editsResolved)
            assertEquals(2f, asset.aspectRatio)
        }
    }

    @Test
    fun timelineSessionResetDiscardsRetainedMetadata() = runTest {
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"2026-02","count":1}]"""
                "/api/timeline/bucket" -> timelineBucket(listOf("edited"))
                else -> error("A replacement session must not reuse edit knowledge for ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))
            timelineRepository.syncBuckets().getOrThrow()

            session.mutate {
                timelineRepository.clearCacheForSessionMutation()
                database.assetDao().clearAll()
            }
            timelineRepository.syncBuckets().getOrThrow()
            timelineRepository.syncBucketAssets("2026-02").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-02").single()
            assertEquals("", asset.fileName)
            assertEquals(false, asset.isEdited)
            assertEquals(false, asset.editsResolved)
            assertEquals(2f, asset.aspectRatio)
        }
    }

    @Test
    fun timelineSuccessfulFullPassAfterNewMetadataRetiresGenuinelyRemovedEdit() = runTest {
        var metadataRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> {
                    metadataRequests++
                    if (metadataRequests == 1) {
                        """[{"timeBucket":"2026-01","count":1}]"""
                    } else {
                        """[{"timeBucket":"2026-02","count":1}]"""
                    }
                }
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-01" -> timelineBucket(emptyList())
                    "2026-02" -> timelineBucket(listOf("remaining"))
                    "2026-03" -> timelineBucket(listOf("edited"))
                    else -> error("Unexpected bucket ${request.url}")
                }
                else -> error("Retired edit knowledge must not request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            timelineRepository.syncBuckets().getOrThrow()
            timelineRepository.syncBucketAssets("2026-01").getOrThrow()
            val newer = timelineRepository.syncBuckets().getOrThrow()

            val result = timelineRepository.syncAllBucketAssets(newer.buckets).getOrThrow()
            assertTrue(result.failedBucketIds.isEmpty())
            assertTrue(database.assetDao().getAssetsByIds(listOf("edited")).isEmpty())
            database.timelineDao().upsertBuckets(listOf(TimelineBucketEntity("2026-03", "", 1, 1)))
            timelineRepository.syncBucketAssets("2026-03").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-03").single()
            assertEquals("", asset.fileName)
            assertEquals(false, asset.isEdited)
            assertEquals(2f, asset.aspectRatio)
        }
    }

    @Test
    fun timelinePartialFullPassKeepsRetainedEditForFailedDestinationRetry() = runTest {
        var failDestination = true
        var detailRequests = 0
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" ->
                    """[{"timeBucket":"2026-03","count":1},{"timeBucket":"2026-02","count":1}]"""
                "/api/timeline/bucket" -> when (request.url.parameters["timeBucket"]) {
                    "2026-02" -> timelineBucket(listOf("remaining"))
                    "2026-03" -> {
                        if (failDestination) error("Unavailable destination bucket")
                        timelineBucket(listOf("edited"))
                    }
                    else -> error("Unexpected bucket ${request.url}")
                }
                "/api/assets/edited" -> {
                    detailRequests++
                    assetDetail("edited", isEdited = true)
                }
                "/api/assets/edited/edits" -> {
                    editRequests++
                    croppedEdits
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))
            timelineRepository.syncBuckets().getOrThrow()
            // Make cleanup eligible; the failed sibling must prevent retirement.
            val metadata = timelineRepository.syncBuckets().getOrThrow()

            val result = timelineRepository.syncAllBucketAssets(metadata.buckets).getOrThrow()
            assertEquals(setOf("2026-02"), result.successfulBucketIds)
            assertEquals(setOf("2026-03"), result.failedBucketIds)
            failDestination = false
            timelineRepository.syncBucketAssets("2026-03").getOrThrow()

            val asset = database.assetDao().getTimelineAssets("2026-03").single()
            assertEquals("edited.jpg", asset.fileName)
            assertTrue(asset.isEdited)
            assertEquals(0.5f, asset.aspectRatio)
            assertEquals(1, detailRequests)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineConcurrentSharedMetadataChangePreservesNewerCache() = runTest {
        val detailStarted = CompletableDeferred<Unit>()
        val releaseDetail = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(listOf("edited"))
                "/api/assets/edited" -> {
                    detailStarted.complete(Unit)
                    releaseDetail.await()
                    assetDetail("edited", isEdited = false)
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            val pending = async { timelineRepository.syncBucketAssets("2026-01") }
            detailStarted.await()
            val newer = database.assetDao().getTimelineAssets("2026-01").single()
                .copy(fileName = "newer.jpg", aspectRatio = 0.25f)
            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(newer))
                }
            }
            releaseDetail.complete(Unit)

            assertTrue(pending.await().isFailure)
            assertEquals(listOf(newer), database.assetDao().getTimelineAssets("2026-01"))
        }
    }

    @Test
    fun timelineEditedRevalidationSharesOneRequestBoundAcrossBuckets() = runTest {
        val activeRequests = AtomicInteger()
        val peakRequests = AtomicInteger()
        val detailRequests = AtomicInteger()
        val editRequests = AtomicInteger()
        val idsByBucket = mapOf(
            "2026-01" to List(16) { "first-$it" },
            "2026-02" to List(16) { "second-$it" }
        )
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            val body = when {
                path == "/api/server/version" -> serverVersion
                path == "/api/timeline/bucket" -> timelineBucket(idsByBucket.getValue(requireNotNull(request.url.parameters["timeBucket"])))
                path.startsWith("/api/assets/") -> {
                    val active = activeRequests.incrementAndGet()
                    peakRequests.updateAndGet { maxOf(it, active) }
                    try {
                        // Keep requests overlapping so a per-bucket semaphore would exceed the cap.
                        delay(25)
                        if (path.endsWith("/edits")) {
                            editRequests.incrementAndGet()
                            croppedEdits
                        } else {
                            detailRequests.incrementAndGet()
                            assetDetail(path.substringAfterLast('/'), isEdited = true)
                        }
                    } finally {
                        activeRequests.decrementAndGet()
                    }
                }
                else -> error("Unexpected request $path")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            database.timelineDao().upsertBuckets(idsByBucket.entries.mapIndexed { i, (bucket, ids) ->
                TimelineBucketEntity(bucket, "", ids.size, i)
            })
            database.assetDao().upsertAssets(idsByBucket.values.flatten().map { id ->
                assetEntity(id).copy(isEdited = true, editsResolved = true, aspectRatio = 0.75f)
            })

            idsByBucket.keys.map { bucket ->
                async { timelineRepository.syncBucketAssets(bucket).getOrThrow() }
            }.awaitAll()

            assertEquals(32, detailRequests.get())
            assertEquals(32, editRequests.get())
            assertTrue(peakRequests.get() in 2..8, "Peak additional requests: ${peakRequests.get()}")
        }
    }

    @Test
    fun removedAssetCandidatesRespectEveryOwnerAndRollbackAtomically() = runTest {
        withRepository(albumAssetEngine()) {
            val ids = listOf("timeline", "album", "person", "unreferenced", "unrelated")
            database.assetDao().upsertAssets(ids.map(::assetEntity))
            database.timelineDao().replaceBucketRefs("2026-01", listOf(TimelineAssetCrossRef("2026-01", "timeline", 0)))
            database.albumDao().replaceAlbumRefs("album-1", listOf(AlbumAssetCrossRef("album-1", "album", 0)))
            database.personDao().replacePersonRefs("person-1", listOf(PersonAssetCrossRef("person-1", "person", 0)))
            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    database.assetDao().pruneRemovedAssetCandidates(ids - "unrelated")
                }
            }
            assertEquals(setOf("timeline", "album", "person", "unrelated"), database.assetDao().getAssetsByIds(ids).map { it.id }.toSet())

            assertFailsWith<IllegalStateException> {
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        database.personDao().clearPersonRefs("person-1")
                        database.assetDao().pruneRemovedAssetCandidates(listOf("person"))
                        error("Roll back reference removal and pruning")
                    }
                }
            }
            assertEquals(listOf("person"), database.personDao().getPersonAssetRefOrders("person-1").map { it.assetId })
            assertEquals(1, database.assetDao().getAssetsByIds(listOf("person")).size)

            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    database.timelineDao().clearTimelineRefsForBucket("2026-01")
                    database.albumDao().clearAlbumRefs("album-1")
                    database.personDao().clearPersonRefs("person-1")
                    database.assetDao().pruneRemovedAssetCandidates(ids - "unrelated")
                }
            }
            assertEquals(listOf("unrelated"), database.assetDao().getAssetsByIds(ids).map { it.id })
        }
    }

    @Test
    fun timelineRemovedBucketPrunesItsLastReferencesButKeepsAlbumAssets() = runTest {
        val engine = MockEngine { request ->
            respond(when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> "[]"
                else -> error("Unexpected request ${request.url.encodedPath}")
            }, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("shared" to 0))
            database.assetDao().upsertAssets(listOf(assetEntity("only-timeline")))
            database.timelineDao().replaceBuckets(listOf(TimelineBucketEntity("2026-01", "", 2, 0)))
            database.timelineDao().replaceBucketRefs("2026-01", listOf(
                TimelineAssetCrossRef("2026-01", "shared", 0),
                TimelineAssetCrossRef("2026-01", "only-timeline", 1)
            ))

            timelineRepository.syncBuckets().getOrThrow()

            assertEquals(listOf("shared"), database.assetDao().getAssetsByIds(listOf("shared", "only-timeline")).map { it.id })
        }
    }

    @Test
    fun fullOwnerPreparationAboveSqliteBindLimitRetainsCachedEditAspects() = runTest {
        withRepository(albumAssetEngine()) {
            // Exceed the bind limit with matching boundary rows and one recrop without EXIF.
            val assetCount = 32_767
            val editedIds = setOf("image-0", "image-1", "image-${assetCount - 1}")
            val responses = List(assetCount) { index ->
                val id = "image-$index"
                AssetResponse(
                    id = id,
                    isEdited = id in editedIds,
                    width = if (index == 1) 400 else 200,
                    height = if (index == 1) 200 else 400
                )
            }
            database.assetDao().upsertAssets(
                editedIds.map { id ->
                    assetEntity(id).copy(isEdited = true, editsResolved = true, aspectRatio = 0.5f)
                }
            )

            val prepared = prepareDetailAssetEntities(responses, database.assetDao(), editsEnricher)

            assertEquals(assetCount, prepared.size)
            assertEquals(responses.map { it.id }, prepared.map { it.id })
            assertTrue(prepared.first().editsResolved)
            assertTrue(prepared.last().editsResolved)
            assertEquals(0.5f, prepared.first().aspectRatio)
            assertEquals(0.5f, prepared.last().aspectRatio)
            assertFalse(prepared[1].editsResolved)
            assertEquals(2f, prepared[1].aspectRatio)
        }
    }

    @Test
    fun remoteRecropReplacesTheExactAspectAndUnchangedDerivativesAvoidAnotherLookup() = runTest {
        var width = 101
        var height = 200
        var edits = croppedEdits
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> """{"assets":{"items":[{
                    "id":"edited","isEdited":true,"width":$width,"height":$height,
                    "exifInfo":{"exifImageWidth":400,"exifImageHeight":200}
                }]}}"""
                "/api/assets/edited/edits" -> {
                    editRequests++
                    edits
                }
                else -> error("Unexpected album request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            val dao = database.albumDao()
            assertTrue(repository.syncAlbumAssetsPage("album-1", 1).getOrThrow().changed)
            assertEquals(0.5f, dao.getAlbumAssets("album-1").single().aspectRatio)
            assertFalse(repository.syncAllAlbumAssets("album-1").getOrThrow().changed)
            assertEquals(1, editRequests)

            width = 200
            height = 100
            edits = """{"edits":[{"action":"crop","parameters":{"width":200,"height":100}}]}"""
            assertTrue(repository.syncAllAlbumAssets("album-1").getOrThrow().changed)
            val recropped = dao.getAlbumAssets("album-1").single()
            assertEquals(2f, recropped.aspectRatio)
            assertTrue(recropped.editsResolved)
            assertEquals(2, editRequests)

            // Same aspect, but different derivative dimensions and an unusable edits response.
            width = 400
            height = 200
            edits = "{}"
            assertFalse(repository.syncAlbumAssetsPage("album-1", 1).getOrThrow().changed)
            assertFalse(dao.getAlbumAssets("album-1").single().editsResolved)
            edits = croppedEdits
            assertTrue(repository.syncAlbumAssetsPage("album-1", 1).getOrThrow().changed)
            assertEquals(0.5f, dao.getAlbumAssets("album-1").single().aspectRatio)
            assertEquals(4, editRequests)
        }
    }

    @Test
    fun revisionRecheckReadsOnlyCandidateBatchesAndRejectsALateSaveInTheLastBatch() = runTest {
        withRepository(albumAssetEngine()) {
            val dao = database.assetDao()
            val candidates = List(501) { assetEntity("image-$it") }
            val last = AssetEditRevisionEntity(candidates.last().id, "old", false)
            dao.upsertEditRevision(last)
            val before = dao.editRevisionSnapshot()
            dao.upsertEditRevision(AssetEditRevisionEntity("unrelated", "new", false))
            val batches = mutableListOf<List<String>>()
            val recording = object : AssetDao by dao {
                override suspend fun getEditRevisions(): List<AssetEditRevisionEntity> =
                    error("Unexpected full revision scan")

                override suspend fun getEditRevisionsForAssets(assetIds: List<String>): List<AssetEditRevisionEntity> {
                    batches.add(assetIds)
                    return dao.getEditRevisionsForAssets(assetIds)
                }
            }
            recording.checkEditRevisions(before, candidates)
            assertEquals(listOf(500, 1), batches.map { it.size })
            assertEquals(candidates.map { it.id }, batches.flatten())
            dao.upsertEditRevision(last.copy(revision = "new"))
            assertFailsWith<IllegalStateException> { recording.checkEditRevisions(before, candidates) }
        }
    }

    @Test
    fun newlyResolvedFlagWritesBatchOnlyTheIdsThatChanged() = runTest {
        withRepository(albumAssetEngine()) {
            val rows = List(502) { assetEntity("edit-$it").copy(isEdited = true, editsResolved = it == 0) }
            val dao = database.assetDao()
            dao.upsertAssets(rows)
            val batches = mutableListOf<List<String>>()
            val recordingDao = object : AssetDao by dao {
                override suspend fun markEditsResolved(assetIds: List<String>) {
                    batches.add(assetIds)
                    dao.markEditsResolved(assetIds)
                }
            }
            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    recordingDao.updateDetailEditResolution(
                        rows.associateBy { it.id },
                        rows.map { it.copy(editsResolved = true) }
                    )
                }
            }
            assertEquals(listOf(500, 1), batches.map { it.size })
            assertEquals(rows.drop(1).map { it.id }, batches.flatten())
            assertTrue(dao.getAssetsByIds(listOf(rows.last().id)).single().editsResolved)
        }
    }

    @Test
    fun equalResolvedAspectIsPersistedByAlbumPageAndFullRefreshWithoutClearingMosaic() = runTest {
        var editRequests = 0
        val image = assetDetail("edited", isEdited = true)
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> """{"assets":{"items":[$image,{"id":"plain"}]}}"""
                "/api/assets/edited/edits" -> {
                    editRequests++
                    """{"edits":[{"action":"rotate","parameters":{"angle":180}}]}"""
                }
                else -> error("Unexpected album request ${request.url}")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("edited" to 0, "plain" to 1))
            val approximate = assetEntity("edited").copy(fileName = "edited.jpg", isEdited = true, aspectRatio = 2f)
            val mosaic = database.detailMosaicCacheDao()
            val assignment = DetailMosaicAssignmentEntity(
                "ALBUM", "album-1", "DAY", 4, 0, "section", "families", "fingerprint", "[]", 1
            )
            mosaic.upsertAssignments(listOf(assignment))
            database.rejectDetailRefWrites("album_asset_refs")
            database.useWriterConnection { writer ->
                writer.execSQL("""CREATE TRIGGER reject_unnecessary_asset_update BEFORE UPDATE ON assets
                    WHEN OLD.id = 'plain' OR (OLD.editsResolved = 1 AND NEW.editsResolved = 1)
                    BEGIN SELECT RAISE(ABORT, 'unexpected asset update'); END""")
            }
            val refreshes = listOf<suspend () -> Boolean>(
                { repository.syncAlbumAssetsPage("album-1", page = 1).getOrThrow().changed },
                { repository.syncAllAlbumAssets("album-1").getOrThrow().changed }
            )
            for (refresh in refreshes) {
                database.assetDao().upsertAssets(listOf(approximate))
                val requestsBefore = editRequests
                assertEquals(false, refresh())
                assertEquals(requestsBefore + 1, editRequests)
                assertEquals(
                    listOf(approximate.copy(editsResolved = true), assetEntity("plain")),
                    database.albumDao().getAlbumAssets("album-1")
                )
                assertEquals(listOf(assignment), mosaic.getAssignments("ALBUM", "album-1", "DAY", 4, "families"))

                assertEquals(false, refresh())
                assertEquals(requestsBefore + 1, editRequests)
            }
        }
    }

    @Test
    fun albumPageForwardJumpClearsSkippedRawRefRange() = runTest {
        val engine = albumAssetEngine(
            searchPage(
                items = listOf("image-1" to "IMAGE", "image-2" to "IMAGE"),
                nextPage = "3"
            )
        )

        withRepository(engine) {
            seedAlbumRefs(
                "album-1",
                listOf(
                    "image-1" to 0,
                    "image-2" to 1,
                    "skipped-first" to 2,
                    "skipped-last" to 3,
                    "page-3" to 4
                )
            )

            val result = repository.syncAlbumAssetsPage("album-1", page = 1, size = 2).getOrThrow()

            assertEquals(true, result.changed)
            assertEquals(3, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "image-2" to 1, "page-3" to 4),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun albumPageForwardJumpWithChangedWindowTruncatesTail() = runTest {
        val engine = albumAssetEngine(
            searchPage(
                items = listOf("image-1" to "IMAGE", "image-2" to "IMAGE"),
                nextPage = "3"
            )
        )

        withRepository(engine) {
            seedAlbumRefs(
                "album-1",
                listOf(
                    "old-1" to 0,
                    "old-2" to 1,
                    "skipped-first" to 2,
                    "skipped-last" to 3,
                    "page-3" to 4
                )
            )

            val result = repository.syncAlbumAssetsPage("album-1", page = 1, size = 2).getOrThrow()

            assertEquals(true, result.changed)
            assertEquals(3, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "image-2" to 1),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
            assertTrue(database.assetDao().getAssetsByIds(listOf("old-1", "old-2", "skipped-first", "skipped-last", "page-3")).isEmpty())
        }
    }

    @Test
    fun albumPageSelfHealsCompactRefsWithoutReportingContentChange() = runTest {
        val engine = albumAssetEngine(
            searchPage(
                items = listOf(
                    "image-1" to "IMAGE",
                    "audio-1" to "AUDIO",
                    "video-1" to "VIDEO"
                )
            )
        )

        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("image-1" to 0, "video-1" to 1))

            val result = repository.syncAlbumAssetsPage("album-1", page = 1, size = 4).getOrThrow()

            assertEquals(false, result.changed)
            assertEquals(null, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "video-1" to 2),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun albumPageRejectsOverflowingForwardTokenAndPreservesCachedRefs() = runTest {
        val engine = albumAssetEngine(
            searchPage(items = listOf("new-asset" to "IMAGE"), nextPage = "8589936")
        )

        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("old-asset" to 0))

            val result = repository.syncAlbumAssetsPage("album-1", page = 1, size = 250)

            assertTrue(result.isFailure)
            assertIs<ImmichPaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(
                listOf("old-asset" to 0),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun albumFullRefreshAcceptsForwardTerminalPageSequence() = runTest {
        val engine = albumAssetEngine(
            searchPage(items = listOf("image-1" to "IMAGE"), nextPage = "3"),
            searchPage(items = listOf("video-1" to "VIDEO"))
        )

        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("old-asset" to 0))

            val result = repository.syncAllAlbumAssets("album-1").getOrThrow()

            assertEquals(true, result.changed)
            assertEquals(null, result.nextPage)
            assertEquals(
                listOf("image-1" to 0, "video-1" to 500),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
            assertTrue(database.assetDao().getAssetsByIds(listOf("old-asset")).isEmpty())
        }
    }

    @Test
    fun albumFullRefreshRejectsCycleAndPreservesCachedRefs() = runTest {
        val engine = albumAssetEngine(
            searchPage(items = listOf("new-1" to "IMAGE"), nextPage = "2"),
            searchPage(items = listOf("new-2" to "IMAGE"), nextPage = "1")
        )

        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("old-asset" to 0))

            val result = repository.syncAllAlbumAssets("album-1")

            assertTrue(result.isFailure)
            assertIs<ImmichPaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(
                listOf("old-asset" to 0),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun albumFullRefreshRejectsOverflowingForwardTokenBeforeNextSearch() = runTest {
        var metadataRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> {
                    metadataRequests++
                    searchPage(items = listOf("new-asset" to "IMAGE"), nextPage = "8589936")
                }
                else -> error("Unexpected album request ${request.url}")
            }
            respond(body, headers = jsonHeaders)
        }

        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("old-asset" to 0))

            val result = repository.syncAllAlbumAssets("album-1")

            assertTrue(result.isFailure)
            assertIs<ImmichPaginationCompatibilityException>(result.exceptionOrNull())
            assertEquals(1, metadataRequests)
            assertEquals(
                listOf("old-asset" to 0),
                database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId to it.sortOrder }
            )
        }
    }

    @Test
    fun topLevelOnlyEditKeepsTheCachedTimelineBucketUntilOrientedExifIsAvailable() = runTest {
        var exif = ""
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(listOf("new", "edited"))
                "/api/assets/edited" ->
                    """{"id":"edited","isEdited":true,"width":400,"height":200$exif}"""
                "/api/assets/edited/edits" -> {
                    editRequests++
                    """{"edits":[{"action":"rotate","parameters":{"angle":90}}]}"""
                }
                else -> error("Unexpected Timeline request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            database.assetDao().refreshTimelineBucketSnapshots(listOf("2026-01"))
            val before = database.assetDao().getTimelineAssets("2026-01")
            val snapshot = database.timelineDao().getAllBucketSnapshots().single()

            assertTrue(timelineRepository.syncBucketAssets("2026-01").isFailure)
            assertEquals(before, database.assetDao().getTimelineAssets("2026-01"))
            assertEquals(listOf(snapshot), database.timelineDao().getAllBucketSnapshots())
            assertTrue(database.assetDao().getAssetsByIds(listOf("new")).isEmpty())
            assertEquals(0, editRequests)

            exif = ""","exifInfo":{"exifImageWidth":400,"exifImageHeight":200,"orientation":"6"}"""
            assertTrue(timelineRepository.syncBucketAssets("2026-01").getOrThrow().changed)
            val edited = database.assetDao().getAssetsByIds(listOf("edited")).single()
            assertEquals(2f, edited.aspectRatio)
            assertTrue(edited.editsResolved)
            assertEquals(1, editRequests)
        }
    }

    @Test
    fun timelineRepositoryFiltersArchivedRowsAndKeepsVerifiedAssetsOnMalformedRefresh() = runTest {
        val timeBucket = "2026-01"
        var bucketBody = timelineBucket(
            ids = listOf("archived", "visible", "locked"),
            visibility = listOf("archive", "timeline", "locked")
        )
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> {
                    assertEquals("timeline", request.url.parameters["visibility"])
                    assertEquals("true", request.url.parameters["withStacked"])
                    """[{"timeBucket":"$timeBucket","count":1}]"""
                }
                "/api/timeline/bucket" -> {
                    assertEquals("timeline", request.url.parameters["visibility"])
                    assertEquals("true", request.url.parameters["withStacked"])
                    bucketBody
                }
                else -> error("Unexpected Timeline request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            timelineRepository.syncBuckets().getOrThrow()
            timelineRepository.syncBucketAssets(timeBucket).getOrThrow()
            val before = timelineRepository.getBucketSnapshot(timeBucket)
            assertEquals(listOf("visible"), before.assets.map { it.id })
            assertTrue(database.assetDao().getAssetsByIds(listOf("archived", "locked")).isEmpty())

            bucketBody = """{"id":["partial"]}"""
            assertTrue(timelineRepository.syncBucketAssets(timeBucket).isFailure)
            assertEquals(before, timelineRepository.getBucketSnapshot(timeBucket))
            assertTrue(database.assetDao().getAssetsByIds(listOf("partial")).isEmpty())
        }
    }

    @Test
    fun unresolvedTimelineEditUsesProvisionalGeometryAndRetriesUnchangedMembership() = runTest {
        val timeBucket = "2026-01"
        val orientedExif = ""","exifInfo":{"exifImageWidth":400,"exifImageHeight":200,"orientation":"6"}"""
        var detail = """{"id":"wrong","isEdited":true,"width":400,"height":200}"""
        var editsAvailable = false
        var editRequests = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/bucket" -> timelineBucket(listOf("new", "edited"))
                "/api/assets/edited" -> detail
                "/api/assets/edited/edits" -> {
                    editRequests++
                    if (!editsAvailable) {
                        return@MockEngine respond("{}", status = HttpStatusCode.Unauthorized, headers = jsonHeaders)
                    }
                    """{"edits":[{"action":"rotate","parameters":{"angle":90}}]}"""
                }
                else -> error("Unexpected Timeline request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            val unresolved = database.assetDao().getAssetsByIds(listOf("edited")).single()
                .copy(editsResolved = false, aspectRatio = 0.75f)
            database.assetDao().upsertAssets(listOf(unresolved))
            val before = database.assetDao().getTimelineAssets(timeBucket)

            assertTrue(timelineRepository.syncBucketAssets(timeBucket).isFailure)
            detail = """{"id":"edited","isEdited":true,"width":400,"height":200$orientedExif}"""
            assertTrue(timelineRepository.syncBucketAssets(timeBucket).isFailure)
            assertEquals(before, database.assetDao().getTimelineAssets(timeBucket))
            assertTrue(database.assetDao().getAssetsByIds(listOf("new")).isEmpty())
            assertEquals(1, editRequests)

            detail = """{"id":"edited","isEdited":true,"width":400,"height":200}"""
            assertTrue(timelineRepository.syncBucketAssets(timeBucket).getOrThrow().changed)
            val provisional = timelineRepository.getAssetsForBucket(timeBucket)
            assertEquals(listOf("new", "edited"), provisional.map { it.id })
            val provisionalEdit = database.assetDao().getAssetsByIds(listOf("edited")).single()
            assertFalse(provisionalEdit.editsResolved)
            assertTrue(provisionalEdit.isEdited)
            assertTrue(provisionalEdit.aspectRatio.isFinite() && provisionalEdit.aspectRatio > 0f)
            assertEquals(1, editRequests)

            detail = assetDetail("edited", isEdited = true)
            editsAvailable = true
            assertTrue(timelineRepository.syncBucketAssets(timeBucket).getOrThrow().changed)
            val exact = database.assetDao().getAssetsByIds(listOf("edited")).single()
            assertTrue(exact.editsResolved)
            assertEquals(0.5f, timelineRepository.getAssetsForBucket(timeBucket).last().aspectRatio)
            assertEquals(2, editRequests)
        }
    }

    @Test
    fun timelineDateSelectionUsesVerifiedUtcAcrossAlbumUpdatesAndOfflineReopen() = runTest {
        val timeBucket = "2026-01"
        val previousZone = TimeZone.getDefault()
        val beforeMidnight = LocalDate(2026, 1, 14)
        val afterMidnight = LocalDate(2026, 1, 15)
        val localExifDate = "2026-01-15T00:15:00"
        val ids = listOf("after", "before")
        var dates = listOf("2026-01-15T06:15:00Z", "2026-01-15T05:45:00Z")
        var offline = false
        val engine = MockEngine { request ->
            check(!offline) { "Cache reads must work without the transport" }
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> """[{"timeBucket":"$timeBucket","count":2}]"""
                "/api/timeline/bucket" -> timelineBucket(ids, fileCreatedAt = dates)
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> """{"assets":{"items":[{"id":"before","type":"IMAGE",
                    "fileCreatedAt":"2026-01-15T08:00:00Z"}]}}"""
                "/api/assets/before" -> """{"id":"before","fileCreatedAt":"2026-01-15T08:00:00Z",
                    "exifInfo":{"dateTimeOriginal":"$localExifDate"}}"""
                else -> error("Unexpected Timeline date request")
            }
            respond(body, headers = jsonHeaders)
        }
        suspend fun assertDateSelection(repository: TimelineRepository) {
            val assets = repository.getAssetsForBucket(timeBucket)
            assertEquals("before", timelineAssetForDate(timeBucket, assets, beforeMidnight)?.id)
            assertEquals("after", timelineAssetForDate(timeBucket, assets, afterMidnight)?.id)
            assertEquals(
                listOf(afterMidnight to listOf("after"), beforeMidnight to listOf("before")),
                timelineDaySections(timeBucket, assets).map { section ->
                    section.date to section.assets.map { it.id }
                }
            )
            assertEquals(assets, repository.getBucketSnapshot(timeBucket).assets)
        }

        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        try {
            withRepository(engine) {
                timelineRepository.syncBuckets().getOrThrow()
                timelineRepository.syncBucketAssets(timeBucket).getOrThrow()
                assertDateSelection(timelineRepository)

                dates = listOf("2026-01-15T00:15:00-06:00", "2026-01-15T05:45:00")
                assertFalse(timelineRepository.syncBucketAssets(timeBucket).getOrThrow().changed)
                assertDateSelection(timelineRepository)

                repository.syncAlbumAssetsPage("album-1", page = 1).getOrThrow()
                assertEquals("2026-01-15T08:00:00Z", repository.getAlbumAssets("album-1").single().createdAt)
                val service = ImmichApiService(client, config)
                val assetRepository = AssetRepository(service, database, config, session)
                assertEquals(localExifDate, assetRepository.getAssetDetail("before").dateTime)
                assertDateSelection(timelineRepository)

                offline = true
                database.close()
                val reopened = openTestDatabase(tempDir)
                try {
                    assertDateSelection(
                        TimelineRepository(
                            reopened, service, reopened.timelineDao(), reopened.assetDao(),
                            reopened.syncMetadataDao(), config, AssetEditsEnricher(service), SessionStateRepository()
                        )
                    )
                } finally {
                    reopened.close()
                }
            }
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }

    @Test
    fun deletedBucketCannotBeRecreatedByItsInFlightResponse() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> serverVersion
                "/api/timeline/buckets" -> "[]"
                "/api/timeline/bucket" -> {
                    fetching.complete(Unit)
                    resume.await()
                    timelineBucket(listOf("late"))
                }
                else -> error("Unexpected Timeline request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedTimelineEditedAsset()
            val pending = async { timelineRepository.syncBucketAssets("2026-01").getOrThrow() }
            fetching.await()
            try {
                assertEquals(setOf("2026-01"), timelineRepository.syncBuckets().getOrThrow().removedBucketIds)
            } finally {
                resume.complete(Unit)
            }
            assertEquals(false, pending.await().changed)
            assertTrue(database.timelineDao().getBuckets().isEmpty())
            assertTrue(database.timelineDao().getTimelineAssetIds("2026-01").isEmpty())
            assertTrue(database.timelineDao().getAllBucketSnapshots().isEmpty())
            assertTrue(database.assetDao().getAssetsByIds(listOf("late")).isEmpty())
        }
    }

    @Test
    fun fullAlbumRefreshComparesAgainstTheLastCommittedRefsAndKeepsListMetadata() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> {
                    fetching.complete(Unit)
                    resume.await()
                    searchPage(listOf("original" to "IMAGE"))
                }
                else -> error("Unexpected Album request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("original" to 0))
            val pending = async { repository.syncAllAlbumAssets("album-1").getOrThrow() }
            fetching.await()
            try {
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        seedAlbumRefs("album-1", listOf("intervening" to 0))
                        val row = requireNotNull(database.albumDao().getAlbum("album-1"))
                        database.albumDao().upsertAlbums(listOf(row.copy(thumbnailAssetId = "new-cover", updatedAt = "new-time")))
                    }
                }
            } finally {
                resume.complete(Unit)
            }
            assertTrue(pending.await().changed)
            assertEquals(listOf("original"), database.albumDao().getAlbumAssetRefOrders("album-1").map { it.assetId })
            val row = requireNotNull(database.albumDao().getAlbum("album-1"))
            assertEquals("new-cover", row.thumbnailAssetId)
            assertEquals("new-time", row.updatedAt)
        }
    }

    @Test
    fun removedAlbumsClearOwnerCachesAndFreshnessInBoundedBatches() = runTest {
        val batches = mutableListOf<List<String>>()
        val ids = List(501) { "album-$it" }
        withRepository(MockEngine { respond("[]", headers = jsonHeaders) }, batches) {
            database.albumDao().upsertAlbums(ids.map { AlbumEntity(it, it, 0, null, "") })
            seedRemovedOwnerRows(database, "ALBUM", "album:", ids)

            repository.syncAlbums().getOrThrow()

            assertEquals(listOf(500, 1), batches.map { it.size })
            assertEquals(ids.toSet(), batches.flatten().toSet())
            assertRemovedOwnerRowsCleared(database, "ALBUM", "album:", ids)
        }
    }

    @Test
    fun lateAlbumDetailCannotRestoreRemovedOwnerOrOverwriteItsReaddedListing() = runTest {
        for (fullRefresh in listOf(false, true)) {
            val fetchingDetail = CompletableDeferred<Unit>()
            val resumeDetail = CompletableDeferred<Unit>()
            var listing = "[]"
            val engine = MockEngine { request ->
                val body = when (request.url.encodedPath) {
                    "/api/albums" -> listing
                    "/api/albums/album-1" -> {
                        if (fetchingDetail.complete(Unit)) resumeDetail.await()
                        albumDetail()
                    }
                    "/api/search/metadata" -> searchPage(listOf("late-photo" to "IMAGE"))
                    else -> error("Unexpected album request")
                }
                respond(body, headers = jsonHeaders)
            }
            withRepository(engine) {
                // Full refresh also exercises an in-flight first open with no cached parent.
                if (!fullRefresh) seedAlbumRefs("album-1", listOf("cached" to 0))
                val pending = async {
                    if (fullRefresh) repository.syncAllAlbumAssets("album-1").getOrThrow()
                    else repository.syncAlbumAssetsPage("album-1", page = 1).getOrThrow()
                }
                fetchingDetail.await()
                try {
                    repository.syncAlbums().getOrThrow()
                    if (fullRefresh) {
                        listing = """[{"id":"album-1","albumName":"Readded"}]"""
                        repository.syncAlbums().getOrThrow()
                    }
                } finally {
                    resumeDetail.complete(Unit)
                }
                assertFailsWith<CancellationException> { pending.await() }
                assertEquals(if (fullRefresh) "Readded" else null, repository.getCachedAlbumName("album-1"))
                assertNull(repository.getAlbumDetailLastSyncedAt("album-1"))
                assertTrue(repository.getAlbumAssets("album-1").isEmpty())
                assertTrue(database.assetDao().getAssetsByIds(listOf("cached", "late-photo")).isEmpty())

                if (fullRefresh) {
                    repository.syncAllAlbumAssets("album-1").getOrThrow()
                    assertEquals(listOf("late-photo"), repository.getAlbumAssets("album-1").map { it.id })
                }
            }
        }
    }

    @Test
    fun albumDetailCanCommitBeforeRemovalAndSurvivesFailedListReplacement() = runTest {
        val fetchingDetail = CompletableDeferred<Unit>()
        val resumeDetail = CompletableDeferred<Unit>()
        var listing = "[]"
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums" -> listing
                "/api/albums/album-1" -> {
                    fetchingDetail.complete(Unit)
                    resumeDetail.await()
                    albumDetail()
                }
                "/api/search/metadata" -> searchPage(listOf("new-photo" to "IMAGE"))
                else -> error("Unexpected album request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("cached" to 0))
            seedAlbumRefs("unrelated", listOf("unrelated-photo" to 0))
            val pending = async { repository.syncAlbumAssetsPage("album-1", page = 1).getOrThrow() }
            fetchingDetail.await()
            try {
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        execSQL("""CREATE TRIGGER reject_album_delete BEFORE DELETE ON albums
                            BEGIN SELECT RAISE(ABORT, 'Album delete rejected'); END""")
                    }
                }
                assertTrue(repository.syncAlbums().isFailure)
                assertEquals(listOf("cached"), repository.getAlbumAssets("album-1").map { it.id })
                database.useWriterConnection { writer ->
                    writer.immediateTransaction { execSQL("DROP TRIGGER reject_album_delete") }
                }

                listing = """[{"id":"album-1","albumName":"Retained"}]"""
                repository.syncAlbums().getOrThrow()
                assertNull(repository.getCachedAlbumName("unrelated"))
            } finally {
                resumeDetail.complete(Unit)
            }
            pending.await()
            assertEquals(listOf("new-photo"), repository.getAlbumAssets("album-1").map { it.id })

            listing = "[]"
            repository.syncAlbums().getOrThrow()
            assertTrue(repository.getAlbumAssets("album-1").isEmpty())
            assertNull(repository.getCachedAlbumName("album-1"))
            assertNull(repository.getAlbumDetailLastSyncedAt("album-1"))
            assertTrue(database.assetDao().getAssetsByIds(listOf("new-photo")).isEmpty())
        }
    }

    @Test
    fun successfulLogoutCancelsAnAlbumDetailBeforeItCanWriteForTheNextSession() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> {
                    fetching.complete(Unit)
                    release.await()
                    searchPage(listOf("old-session" to "IMAGE"))
                }
                else -> error("Unexpected album request")
            }
            respond(body, headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("cached" to 0))
            val pending = async { repository.syncAlbumAssetsPage("album-1", page = 1) }
            fetching.await()
            try {
                collectionLogout(session, config, repository::clearCacheForSessionMutation)().getOrThrow()
            } finally {
                release.complete(Unit)
            }

            assertFailsWith<CancellationException> { pending.await() }
            assertNull(repository.getCachedAlbumName("album-1"))
            assertTrue(repository.getAlbumAssets("album-1").isEmpty())
            assertTrue(database.assetDao().getAssetsByIds(listOf("old-session")).isEmpty())
            assertEquals(0, session.registeredJobCount())
        }
    }

    @Test
    fun malformedAlbumPagesKeepCachedMembershipButExplicitEmptyClearsIt() = runTest {
        val engine = albumAssetEngine(
            """{"assets":{}}""",
            searchPage(listOf("partial" to "IMAGE"), nextPage = "2"),
            """{"assets":{"items":{}}}""",
            searchPage(emptyList())
        )
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("cached" to 0))
            val before = repository.getAlbumAssets("album-1")
            val freshness = AlbumRepository.SYNC_SCOPE_ALBUM_PREFIX + "album-1"
            database.syncMetadataDao().upsert(SyncMetadataEntity(freshness, 123))

            assertTrue(repository.syncAlbumAssetsPage("album-1", page = 1).isFailure)
            assertEquals(before, repository.getAlbumAssets("album-1"))
            assertTrue(repository.syncAllAlbumAssets("album-1").isFailure)
            assertEquals(before, repository.getAlbumAssets("album-1"))
            assertEquals(123L, repository.getAlbumDetailLastSyncedAt("album-1"))
            assertTrue(database.assetDao().getAssetsByIds(listOf("partial")).isEmpty())

            assertTrue(repository.syncAllAlbumAssets("album-1").getOrThrow().changed)
            assertTrue(repository.getAlbumAssets("album-1").isEmpty())
        }
    }

    @Test
    fun failedLogoutClearsAlbumRefreshStateAndShellRefreshRetries() = runTest {
        val fetching = CompletableDeferred<Unit>()
        val releaseHeldResponse = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val engine = MockEngine { request ->
            assertEquals("/api/albums", request.url.encodedPath)
            if (requests.incrementAndGet() == 1) {
                fetching.complete(Unit)
                releaseHeldResponse.await()
            }
            respond("""[{"id":"retried","albumName":"Retried"}]""", headers = jsonHeaders)
        }
        withRepository(engine) {
            seedAlbumRefs("album-1", listOf("cached" to 0))
            val tracker = SyncActivityTracker(object : PlatformSyncActivityNotifier {
                override fun onActiveSyncCountChanged(activeCount: Int) = Unit
            })
            val viewModel = AlbumListViewModel(GetAlbumsUseCase(repository), tracker)
            try {
                fetching.await()
                assertTrue(viewModel.state.value.isSyncing)
                val ownerEpoch = session.ownerEpochSnapshot()
                val failedLogout = collectionLogout(session, config) { error("Cache clear failed") }
                assertTrue(failedLogout().isFailure)

                val cancelled = viewModel.state.value
                assertFalse(cancelled.isSyncing)
                assertFalse(cancelled.isBuilding)
                assertNull(cancelled.error)
                assertNull(cancelled.bannerError)
                assertEquals(0, tracker.activeCount.value)
                assertEquals(0, session.registeredJobCount())
                assertEquals(ownerEpoch, session.ownerEpochSnapshot())
                assertEquals(listOf("cached"), repository.getAlbumAssets("album-1").map { it.id })

                viewModel.refreshAll()
                viewModel.state.first { it.albums.map { album -> album.id } == listOf("retried") && !it.isSyncing }
                tracker.activeCount.first { it == 0 }
                assertEquals(2, requests.get())

                val logout = collectionLogout(session, config, repository::clearCacheForSessionMutation)
                logout().getOrThrow()
                assertEquals(ownerEpoch + 1, session.ownerEpochSnapshot())
                assertEquals("", config.getServerUrl())
                viewModel.state.first { it.albums.isEmpty() }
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
        val tempDir = Files.createTempDirectory("immichgallery-album-test").toFile()
        val database = openTestDatabase(tempDir)
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "test-key")
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, config)
        val session = SessionStateRepository()
        val editsEnricher = AssetEditsEnricher(service)
        val repository = AlbumRepository(
            database = database,
            apiService = service,
            albumDao = database.albumDao(),
            assetDao = database.assetDao(),
            syncMetadataDao = database.syncMetadataDao(),
            serverConfigRepository = config,
            editsEnricher = editsEnricher,
            detailMosaicCacheDao = database.detailMosaicCacheDao().recordOwnerClearBatches(ownerClearBatches),
            sessionStateRepository = session
        )
        val timelineRepository = TimelineRepository(
            database, service, database.timelineDao(), database.assetDao(),
            database.syncMetadataDao(), config, editsEnricher, session
        )
        try {
            RepositoryHarness(database, repository, client, tempDir, editsEnricher, timelineRepository, session, config).block()
        } finally {
            client.close()
            database.close()
            tempDir.deleteRecursively()
        }
    }

    private fun openTestDatabase(tempDir: File): AppDatabase =
        Room.databaseBuilder<AppDatabase>(
            name = File(tempDir, "test.db").absolutePath
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(MIGRATION_1_2)
            .build()

    private data class RepositoryHarness(
        val database: AppDatabase,
        val repository: AlbumRepository,
        val client: HttpClient,
        val tempDir: File,
        val editsEnricher: AssetEditsEnricher,
        val timelineRepository: TimelineRepository,
        val session: SessionStateRepository,
        val config: ServerConfigRepository
    )

    private suspend fun RepositoryHarness.seedTimelineEditedAsset() {
        database.timelineDao().upsertBuckets(listOf(TimelineBucketEntity("2026-01", "", 1, 0)))
        database.assetDao().upsertAssets(listOf(
            assetEntity("edited").copy(fileName = "edited.jpg", isEdited = true, editsResolved = true, aspectRatio = 0.5f)
        ))
        database.timelineDao().replaceBucketRefs("2026-01", listOf(TimelineAssetCrossRef("2026-01", "edited", 0)))
    }

    private fun assetDetail(id: String, isEdited: Boolean): String =
        """{"id":"$id","type":"IMAGE","originalFileName":"$id.jpg","isEdited":$isEdited,"width":400,"height":200,"exifInfo":{"exifImageWidth":400,"exifImageHeight":200}}"""

    private fun timelineBucket(
        ids: List<String>,
        visibility: List<String> = List(ids.size) { "timeline" },
        fileCreatedAt: List<String> = List(ids.size) { "" }
    ): String {
        fun column(value: String) = ids.joinToString(",", "[", "]") { value }
        fun strings(values: List<String>) = values.joinToString(",", "[", "]") { "\"$it\"" }
        return """{
            "id":${strings(ids)},"createdAt":${column("\"\"")},"fileCreatedAt":${strings(fileCreatedAt)},
            "duration":${column("null")},"isImage":${column("true")},"isFavorite":${column("false")},
            "isTrashed":${column("false")},"livePhotoVideoId":${column("null")},
            "localOffsetHours":${column("0")},"ownerId":${column("\"owner\"")},
            "projectionType":${column("null")},"thumbhash":${column("null")},
            "ratio":${column("2.0")},"visibility":${strings(visibility)}
        }"""
    }

    private suspend fun RepositoryHarness.seedAlbumRefs(
        albumId: String,
        refs: List<Pair<String, Int>>
    ) {
        database.albumDao().upsertAlbums(
            listOf(
                AlbumEntity(
                    id = albumId,
                    name = albumId,
                    assetCount = refs.size,
                    thumbnailAssetId = null,
                    updatedAt = ""
                )
            )
        )
        database.assetDao().upsertAssets(refs.map { (assetId, _) -> assetEntity(assetId) })
        database.albumDao().replaceAlbumRefs(
            albumId,
            refs.map { (assetId, sortOrder) -> AlbumAssetCrossRef(albumId, assetId, sortOrder) }
        )
    }

    private fun albumAssetEngine(vararg bodies: String): MockEngine {
        val responses = ArrayDeque(bodies.toList())
        return MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/albums/album-1" -> albumDetail()
                "/api/search/metadata" -> responses.removeFirst()
                else -> error("Unexpected album request ${request.url}")
            }
            respond(body, headers = jsonHeaders)
        }
    }

    private fun albumDetail(): String =
        """{"id":"album-1","albumName":"album-1","assetCount":0,"order":"desc"}"""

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
        const val serverVersion = """{"major":1,"minor":142,"patch":0}"""
        const val croppedEdits = """{"edits":[{"action":"crop","parameters":{"x":0,"y":0,"width":100,"height":200}}]}"""
        val jsonHeaders = headersOf(
            HttpHeaders.ContentType,
            ContentType.Application.Json.toString()
        )
    }
}

internal fun collectionLogout(
    session: SessionStateRepository,
    config: ServerConfigRepository,
    clear: suspend () -> Unit
): ClearServerConfigAction = ClearServerConfigAction(
    config,
    session,
    object : ServerScopedImageCache {
        override suspend fun rotateAndClearAround(block: suspend () -> Unit) = block()
    },
    ServerScopedStateClearer(listOf(clear))
)

internal suspend fun AppDatabase.rejectDetailRefWrites(table: String) {
    useWriterConnection { writer ->
        for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
            writer.execSQL("""CREATE TRIGGER reject_ref_$operation BEFORE $operation ON $table
                BEGIN SELECT RAISE(ABORT, 'unexpected owner ref write'); END""")
        }
    }
}

internal fun DetailMosaicCacheDao.recordOwnerClearBatches(batches: MutableList<List<String>>?): DetailMosaicCacheDao {
    if (batches == null) return this
    val delegate = this
    return object : DetailMosaicCacheDao by delegate {
        override suspend fun clearOwnerCaches(ownerType: String, ownerIds: List<String>) {
            batches.add(ownerIds)
            delegate.clearOwnerCaches(ownerType, ownerIds)
        }
    }
}

internal suspend fun seedRemovedOwnerRows(database: AppDatabase, ownerType: String, prefix: String, ids: List<String>) {
    database.detailMosaicCacheDao().upsertAssignments(ids.map { id ->
        DetailMosaicAssignmentEntity(ownerType, id, "DAY", 4, 0, "section", "families", "fingerprint", "[]", 1)
    })
    for (id in listOf(ids.first(), ids.last())) {
        database.syncMetadataDao().upsert(SyncMetadataEntity("$prefix$id", 1L))
    }
}

internal suspend fun assertRemovedOwnerRowsCleared(database: AppDatabase, ownerType: String, prefix: String, ids: List<String>) {
    for (id in listOf(ids.first(), ids.last())) {
        assertTrue(database.detailMosaicCacheDao().getAssignments(ownerType, id, "DAY", 4, "families").isEmpty())
        assertEquals(null, database.syncMetadataDao().getLastSyncedAt("$prefix$id"))
    }
}
