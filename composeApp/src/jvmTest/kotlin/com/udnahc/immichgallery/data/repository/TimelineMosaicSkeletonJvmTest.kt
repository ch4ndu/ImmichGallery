package com.udnahc.immichgallery.data.repository

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.MIGRATION_1_2
import com.udnahc.immichgallery.data.local.MIGRATION_2_3
import com.udnahc.immichgallery.data.local.MIGRATION_3_4
import com.udnahc.immichgallery.data.local.MIGRATION_4_5
import com.udnahc.immichgallery.data.local.dao.TIMELINE_MONTH_SCOPE_PREFIX
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.local.dao.TimelineDao
import com.udnahc.immichgallery.data.local.entity.TimelineMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecordKind
import com.udnahc.immichgallery.domain.model.TimelineMosaicAssignmentArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicDisplayArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicPrecomputeResult
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.timelineBucketGeometryHeightForSectionHeights
import com.udnahc.immichgallery.domain.model.timelineMosaicGroupingZoneId
import com.udnahc.immichgallery.domain.model.timelineMosaicSections
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.TimelineCacheException
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketArtifacts
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketGeometryArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometryRequest
import com.udnahc.immichgallery.domain.model.TimelineMosaicSectionGeometryArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicSectionManifestEntry
import com.udnahc.immichgallery.domain.model.mergeRetryResult
import com.udnahc.immichgallery.domain.model.normalizedMosaicFamilies
import com.udnahc.immichgallery.domain.model.timelineMosaicFamiliesKey
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutCoordinator
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutSnapshot
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import com.udnahc.immichgallery.ui.util.PhotoGridLayoutRunner
import com.udnahc.immichgallery.ui.screen.timeline.TimelineSkeletonLoadStatus
import com.udnahc.immichgallery.ui.screen.timeline.TimelineSkeletonStateTest
import com.udnahc.immichgallery.ui.screen.timeline.TimelineViewModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class TimelineMosaicSkeletonJvmTest {
    @Test
    fun snapshotSurvivesBucketMetadataReplacement() = runTest {
        withDatabase {
            seedBucket("2026-01", listOf(asset("a"), asset("b")))
            val before = database.timelineDao().getBucketSnapshots(listOf("2026-01")).single()

            database.timelineDao().replaceBuckets(
                listOf(
                    TimelineBucketEntity("2026-02", "February", 4, 0),
                    TimelineBucketEntity("2026-01", "January", 3, 1)
                )
            )

            assertEquals(before, database.timelineDao().getBucketSnapshots(listOf("2026-01")).single())
        }
    }

    @Test
    fun bucketSnapshotKeepsAssetsAndExpectedCountTogetherDuringMetadataReplacement() = runTest {
        val countRequested = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val bucket = "2026-01"
        val client = HttpClientFactory.create(MockEngine { error("Unexpected network request") })
        try {
            withDatabase(wrapTimelineDao = { dao ->
                object : TimelineDao by dao {
                    override suspend fun getVerifiedBucketCount(timeBucket: String, scopePrefix: String): Int? {
                        val count = dao.getVerifiedBucketCount(timeBucket, scopePrefix)
                        if (countRequested.complete(Unit)) resume.await()
                        return count
                    }
                }
            }) {
                val dao = database.timelineDao()
                dao.replaceBuckets(listOf(TimelineBucketEntity(bucket, "January", 2, 0)))
                seedBucket(bucket, listOf(asset("a"), asset("b")))
                val timeline = timelineRepository(client)
                val reading = async { timeline.getBucketSnapshot(bucket) }
                countRequested.await()
                try {
                    database.useWriterConnection { writer ->
                        writer.immediateTransaction {
                            dao.replaceBuckets(listOf(TimelineBucketEntity(bucket, "January", 1, 0)))
                            dao.replaceBucketRefs(bucket, listOf(TimelineAssetCrossRef(bucket, "a", 0)))
                            database.assetDao().refreshTimelineBucketSnapshots(listOf(bucket))
                        }
                    }
                } finally {
                    resume.complete(Unit)
                }

                val before = reading.await()
                assertEquals(listOf("a", "b"), before.assets.map { it.id })
                assertEquals(2, before.expectedCount)
                val after = timeline.getBucketSnapshot(bucket)
                assertEquals(listOf("a"), after.assets.map { it.id })
                assertEquals(1, after.expectedCount)
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun monthMarkerWriteFailurePreservesSuccessfulSiblingAndRetryCause() = runTest {
        val emptyMonth = "2026-02"
        val populatedMonth = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            fixture.catalog = """[
                {"timeBucket":"$emptyMonth","count":0},
                {"timeBucket":"$populatedMonth","count":2}
            ]"""
            val buckets = timeline.syncBuckets().getOrThrow().buckets
            val emptyBucket = buckets.filter { it.timeBucket == emptyMonth }
            fixture.rejectMarkerWrites(TIMELINE_MONTH_SCOPE_PREFIX + emptyMonth)

            val first = timeline.syncAllBucketAssets(buckets).getOrThrow()
            assertEquals(setOf(populatedMonth), first.successfulBucketIds)
            assertEquals(setOf(emptyMonth), first.failedBucketIds)
            assertEquals(setOf(emptyMonth), first.cacheFailedBucketIds)
            assertNull(timeline.getVerifiedBucketSnapshot(emptyMonth))
            assertEquals(listOf("after", "before"), timeline.getBucketSnapshot(populatedMonth).assets.map { it.id })

            fixture.online = false
            val offline = first.mergeRetryResult(timeline.syncAllBucketAssets(emptyBucket).getOrThrow())
            assertEquals(setOf(emptyMonth), offline.failedBucketIds)
            assertTrue(offline.cacheFailedBucketIds.isEmpty())

            fixture.online = true
            fixture.allowMarkerWrites()
            val repaired = first.mergeRetryResult(timeline.syncAllBucketAssets(emptyBucket).getOrThrow())
            assertEquals(setOf(emptyMonth, populatedMonth), repaired.successfulBucketIds)
            assertTrue(repaired.failedBucketIds.isEmpty())
            assertTrue(repaired.cacheFailedBucketIds.isEmpty())
            assertEquals(0, timeline.getBucketSnapshot(emptyMonth).expectedCount)
        }
    }

    @Test
    fun bucketRemovalCommitsAllMosaicDeletesWithMetadataBeforeAssetSync() = runTest {
        val removed = "2026-01"
        val retained = "2026-02"
        val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        var assetRequests = 0
        val client = HttpClientFactory.create(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/server/version" -> respond("""{"major":1,"minor":142,"patch":0}""", headers = jsonHeaders)
                "/api/timeline/buckets" -> respond(
                    """[{"timeBucket":"2026-02","count":3}]""",
                    headers = jsonHeaders
                )
                "/api/timeline/bucket" -> {
                    assertEquals(retained, request.url.parameters["timeBucket"])
                    assetRequests++
                    respond("asset sync failed", status = HttpStatusCode.InternalServerError)
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
        })
        try {
            withDatabase {
                val dao = database.timelineDao()
                dao.replaceBuckets(listOf(
                    TimelineBucketEntity(removed, "January", 2, 0),
                    TimelineBucketEntity(retained, "February", 2, 1)
                ))
                for (bucket in listOf(removed, retained)) {
                    seedBucket(bucket, listOf(asset("$bucket-a"), asset("$bucket-b")))
                    repository.replaceTimelineMosaicArtifactsForBucketConfig(artifacts(bucket)).getOrThrow()
                }
                val timeline = timelineRepository(client)
                val originalSnapshot = timeline.getBucketSnapshot(removed)
                val allBuckets = setOf(removed, retained)
                assertMosaicArtifactBuckets(allBuckets)

                val hasRemovedArtifacts = MOSAIC_TABLES.joinToString(" OR ") { table ->
                    "EXISTS (SELECT 1 FROM $table WHERE timeBucket = OLD.timeBucket)"
                }
                database.useWriterConnection { writer ->
                    writer.execSQL(
                        """CREATE TRIGGER reject_metadata_write BEFORE DELETE ON timeline_buckets
                            WHEN OLD.timeBucket = '$removed' BEGIN
                                SELECT CASE WHEN $hasRemovedArtifacts
                                    THEN RAISE(ABORT, 'Mosaic artifacts still present')
                                    ELSE RAISE(ABORT, 'test rollback')
                                END;
                            END"""
                    )
                }
                val failure = assertNotNull(timeline.syncBuckets().exceptionOrNull())
                val cacheFailure = assertIs<TimelineCacheException>(failure)
                assertTrue(cacheFailure.cause?.message.orEmpty().contains("test rollback"), cacheFailure.cause?.message)
                assertEquals(originalSnapshot, timeline.getBucketSnapshot(removed))
                assertEquals(allBuckets, dao.getAllBucketSnapshots().map { it.timeBucket }.toSet())
                assertMosaicArtifactBuckets(allBuckets)

                database.useWriterConnection { it.execSQL("DROP TRIGGER reject_metadata_write") }
                assertEquals(setOf(removed), timeline.syncBuckets().getOrThrow().removedBucketIds)
                assertNull(timeline.getVerifiedBucketSnapshot(removed))
                assertEquals(listOf(retained), dao.getAllBucketSnapshots().map { it.timeBucket })
                assertMosaicArtifactBuckets(setOf(retained))

                assertTrue(timeline.syncBucketAssets(retained).isFailure)
                assertEquals(1, assetRequests)
                assertMosaicArtifactBuckets(setOf(retained))
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun sharedAssetWriteFromAnotherOwnerRefreshesTimelineSnapshot() = runTest {
        withDatabase {
            seedBucket("2026-01", listOf(asset("a"), asset("b")))
            val before = database.timelineDao().getBucketSnapshots(listOf("2026-01")).single()

            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(asset("b")))
            assertEquals(before, database.timelineDao().getBucketSnapshots(listOf("2026-01")).single())

            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(
                listOf(asset("b", aspectRatio = 1.5f), asset("album-only"))
            )
            val after = database.timelineDao().getBucketSnapshots(listOf("2026-01")).single()
            assertEquals(
                orderedAssetsFingerprint(database.assetDao().getTimelineAssets("2026-01")),
                after.fingerprintHash
            )
            assertEquals(true, after.fingerprintHash != before.fingerprintHash)
            assertEquals(listOf("2026-01"), database.timelineDao().getAllBucketSnapshots().map { it.timeBucket })
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun detailRowsRepackForChangedGeometryWithoutSyncOrMembershipChanges() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val original = asset("a").copy(isEdited = true).toDomain("https://immich.example")
        var snapshot = PhotoGridDetailLayoutSnapshot(
            assets = listOf(original), availableWidth = 400f, targetRowHeight = DEFAULT_TARGET_ROW_HEIGHT,
            rowHeightBounds = rowHeightBoundsForViewport(600f), groupSize = GroupSize.MONTH,
            viewConfig = ViewConfig(mosaicEnabled = false), displayItems = emptyList()
        )
        var publications = 0
        val coordinator = PhotoGridDetailLayoutCoordinator(
            scope = this, hasSavedTargetRowHeight = true, savedTargetRowHeight = DEFAULT_TARGET_ROW_HEIGHT,
            targetRowHeightScope = RowHeightScope.ALBUM_DETAIL, ownerKey = "album:test", logTag = "DetailCropTest",
            mosaicConfigPreparationCoordinator = MosaicConfigPreparationCoordinator(),
            mosaicWorkScheduler = MosaicWorkScheduler(scope = this),
            getState = { snapshot }, updateState = { snapshot = it(snapshot) }, snapshotOf = { it },
            withAvailableWidth = { state, width, height -> state.copy(availableWidth = width, targetRowHeight = height) },
            withViewportHeight = { state, height, bounds -> state.copy(targetRowHeight = height, rowHeightBounds = bounds) },
            withTargetRowHeight = { state, height -> state.copy(targetRowHeight = height) },
            withGroupSize = { state, size -> state.copy(groupSize = size) },
            withViewConfig = { state, config -> state.copy(viewConfig = config) },
            withDisplayItems = { state, items ->
                publications++
                state.copy(displayItems = items)
            },
            persistTargetRowHeight = { _, _ -> }, persistViewConfig = {},
            backgroundDispatcher = dispatcher, layoutRunner = PhotoGridLayoutRunner(this, dispatcher)
        )
        try {
            coordinator.handleAssetEmission(snapshot.assets)
            testScheduler.runCurrent()
            assertEquals(1, publications)
            val initialRow = snapshot.displayItems.filterIsInstance<RowItem>().single()
            // A same-aspect recrop changes only the separate image revision.
            val previous = snapshot.assets
            snapshot = snapshot.copy(assets = listOf(original))
            coordinator.handleAssetEmission(snapshot.assets, previous)
            testScheduler.runCurrent()
            assertEquals(1, publications)

            snapshot = snapshot.copy(assets = listOf(original.copy(aspectRatio = 2f)))
            coordinator.handleAssetEmission(snapshot.assets, previous)
            testScheduler.runCurrent()
            assertEquals(2, publications)
            val row = snapshot.displayItems.filterIsInstance<RowItem>().single()
            assertTrue(row.rowHeight != initialRow.rowHeight)
            assertEquals(snapshot.assets.single(), row.photos.single().asset)
        } finally {
            coordinator.onCleared()
        }
    }

    @Test
    fun skeletonReadReturnsPersistedRangesUntilSharedAssetChanges() = runTest {
        withDatabase {
            seedBucket("2026-01", listOf(asset("a"), asset("b")))
            repository.replaceTimelineMosaicArtifactsForBucketConfig(artifacts("2026-01")).getOrThrow()

            val skeleton = repository.getTimelineMosaicSkeleton(
                groupSize = TimelineGroupSize.MONTH,
                columnCount = COLUMNS,
                families = families,
                geometryRequest = request
            ).getOrThrow()
            assertEquals(
                listOf(range(0, 1, 100f), range(1, 1, 200f)),
                assertNotNull(skeleton.buckets["2026-01"]).sections.single().ranges
            )

            val detailWrite = asset("a").copy(createdAt = "2026-01-30T09:00:00")
            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(detailWrite))
            assertEquals(skeleton, repository.getTimelineMosaicSkeleton(
                TimelineGroupSize.MONTH, COLUMNS, families, request
            ).getOrThrow())

            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(detailWrite.copy(aspectRatio = 2f)))

            val afterChange = repository.getTimelineMosaicSkeleton(
                groupSize = TimelineGroupSize.MONTH,
                columnCount = COLUMNS,
                families = families,
                geometryRequest = request,
                timeBuckets = setOf("2026-01")
            ).getOrThrow()
            assertNull(afterChange.buckets["2026-01"])
        }
    }

    @Test
    fun legacyDayGeometryAndDisplayRowsMissUntilRebuilt() = runTest {
        withDatabase {
            val bucket = "2026-01"
            val day = TimelineGroupSize.DAY
            seedBucket(bucket, listOf(asset("a"), asset("b")))
            val fresh = artifacts(bucket, day)
            repository.replaceTimelineMosaicArtifactsForBucketConfig(fresh).getOrThrow()
            suspend fun skeleton() = repository.getTimelineMosaicSkeleton(day, COLUMNS, families, request, setOf(bucket)).getOrThrow()
            suspend fun status() = repository.getPersistedMosaicCacheStatus(setOf(bucket), day, COLUMNS, families, request).getOrThrow()

            // Reproduce on-disk rows from the last lexicographic DAY format.
            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    execSQL("UPDATE timeline_bucket_geometry SET geometryVersion = 4")
                    execSQL("UPDATE timeline_mosaic_geometry SET geometryVersion = 4")
                    execSQL("UPDATE timeline_mosaic_display_cache SET displayVersion = 2")
                }
            }
            assertTrue(skeleton().buckets.isEmpty())
            repository.replaceTimelineMosaicArtifactsForBucketConfig(fresh).getOrThrow()
            assertEquals(setOf(bucket), skeleton().buckets.keys)
            assertEquals(setOf(bucket), status().completeBucketIds)

            database.useWriterConnection { it.execSQL("UPDATE timeline_mosaic_display_cache SET displayVersion = 2") }
            val legacyDisplay = status()
            assertEquals(setOf(bucket), legacyDisplay.assignmentGeometryReadyBucketIds)
            assertTrue(legacyDisplay.displayCacheReadyBucketIds.isEmpty())
        }
    }

    @Test
    fun statusReadsBothChunksAndSharedAssetsFromOneSnapshotDuringReplacement() = runTest {
        val firstChunk = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val batchSizes = mutableListOf<Int>()
        withDatabase(wrapTimelineDao = { dao ->
            object : TimelineDao by dao {
                override suspend fun getMosaicAssignments(
                    timeBuckets: List<String>, groupMode: String, columnCount: Int, familiesKey: String
                ): List<TimelineMosaicAssignmentEntity> {
                    val rows = dao.getMosaicAssignments(timeBuckets, groupMode, columnCount, familiesKey)
                    batchSizes += timeBuckets.size
                    if (firstChunk.complete(Unit)) resume.await()
                    return rows
                }
            }
        }) {
            val ids = (0..500).map { "bucket-$it" }.toSet()
            val loaded = setOf(ids.first(), ids.last())
            for (id in loaded) {
                seedBucket(id, listOf(asset("$id-a"), asset("$id-b")))
                repository.replaceTimelineMosaicArtifactsForBucketConfig(artifacts(id)).getOrThrow()
            }
            val skeleton = repository.getTimelineMosaicSkeleton(
                TimelineGroupSize.MONTH, COLUMNS, families, request, ids
            ).getOrThrow()
            assertEquals(loaded, skeleton.buckets.keys)
            val reader = async {
                repository.getPersistedMosaicCacheStatus(ids, TimelineGroupSize.MONTH, COLUMNS, families, request).getOrThrow()
            }
            firstChunk.await()
            try {
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(asset("${ids.first()}-a", 2f)))
                        database.timelineDao().replaceMosaicAssignmentsForBucketConfig(
                            ids.last(), TimelineGroupSize.MONTH.apiValue, COLUMNS, timelineMosaicFamiliesKey(families),
                            assignments = emptyList()
                        )
                    }
                }
            } finally {
                resume.complete(Unit)
            }
            assertEquals(loaded, reader.await().completeBucketIds)
            assertEquals(listOf(500, 1), batchSizes)
            val after = repository.getPersistedMosaicCacheStatus(loaded, TimelineGroupSize.MONTH, COLUMNS, families, request).getOrThrow()
            assertEquals(loaded, after.missingBucketIds)
            assertTrue(after.completeBucketIds.isEmpty())
        }
    }

    @Test
    fun selectiveAndSessionClearsCoverEveryArtifactTableAcrossMoreThan500Buckets() = runTest {
        withDatabase {
            val dao = database.timelineDao()
            val ids = (0..501).map { "bucket-$it" }
            val first = ids.take(1)
            val group = TimelineGroupSize.MONTH.apiValue
            val key = timelineMosaicFamiliesKey(families)
            val width = timelineMosaicGeometryWidthKey(request.availableWidth)
            seedBucket(ids.first(), listOf(asset("a"), asset("b")))
            repository.replaceTimelineMosaicArtifactsForBucketConfig(artifacts(ids.first())).getOrThrow()
            val assignment = dao.getMosaicAssignments(first, group, COLUMNS, key).single()
            val display = dao.getMosaicDisplayCache(first, group, COLUMNS, key, width, TIMELINE_MOSAIC_DISPLAY_CACHE_VERSION).single()
            val section = dao.getMosaicGeometry(first, group, COLUMNS, key, width, TIMELINE_MOSAIC_GEOMETRY_VERSION).single()
            val bucket = dao.getBucketGeometry(first, group, COLUMNS, key, width, TIMELINE_MOSAIC_GEOMETRY_VERSION).single()
            suspend fun populate() {
                dao.upsertMosaicAssignments(ids.map { assignment.copy(timeBucket = it) })
                dao.upsertMosaicDisplayCache(ids.map { display.copy(timeBucket = it) })
                dao.upsertMosaicGeometry(ids.map { section.copy(timeBucket = it) })
                dao.upsertBucketGeometry(ids.map { bucket.copy(timeBucket = it) })
            }
            populate()
            // Fail on a later chunk/table, after earlier deletes would otherwise have committed.
            database.useWriterConnection { writer ->
                writer.execSQL("""CREATE TRIGGER reject_clear BEFORE DELETE ON timeline_bucket_geometry
                    WHEN OLD.timeBucket = 'bucket-500' BEGIN SELECT RAISE(ABORT, 'test rollback'); END""")
            }
            val selected = ids.dropLast(1).toSet()
            assertFails { repository.clearBuckets(selected) }
            assertMosaicArtifactBuckets(ids.toSet())
            assertFails { repository.clearAllForSessionMutation() }
            assertMosaicArtifactBuckets(ids.toSet())
            database.useWriterConnection { it.execSQL("DROP TRIGGER reject_clear") }
            repository.clearBuckets(selected)
            assertMosaicArtifactBuckets(setOf(ids.last()))
            populate()
            repository.clearAllForSessionMutation()
            assertMosaicArtifactBuckets(emptySet())
        }
    }

    private class Harness(
        val database: AppDatabase,
        val repository: TimelineMosaicCacheRepository,
        private val timelineDao: TimelineDao,
        private val config: ServerConfigRepository
    ) {
        fun timelineRepository(client: HttpClient): TimelineRepository {
            val service = ImmichApiService(client, config)
            return TimelineRepository(
                database = database,
                apiService = service,
                timelineDao = timelineDao,
                assetDao = database.assetDao(),
                syncMetadataDao = database.syncMetadataDao(),
                serverConfigRepository = config,
                editsEnricher = AssetEditsEnricher(service),
                sessionStateRepository = SessionStateRepository()
            )
        }

        suspend fun assertMosaicArtifactBuckets(expected: Set<String>) = database.useReaderConnection { reader ->
            for (table in MOSAIC_TABLES) {
                val remaining = reader.usePrepared("SELECT timeBucket FROM $table") { statement ->
                    buildSet { while (statement.step()) add(statement.getText(0)) }
                }
                assertEquals(expected, remaining, table)
            }
        }

        suspend fun seedBucket(timeBucket: String, assets: List<AssetEntity>) {
            val dao = database.timelineDao()
            if (dao.getBucketAssetCount(timeBucket) == null) {
                dao.upsertBuckets(listOf(TimelineBucketEntity(timeBucket, timeBucket, assets.size, 0)))
            }
            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(assets)
            dao.replaceBucketRefs(
                timeBucket,
                assets.mapIndexed { index, asset ->
                    TimelineAssetCrossRef(timeBucket, asset.id, index, asset.createdAt)
                }
            )
            database.assetDao().refreshTimelineBucketSnapshots(listOf(timeBucket))
            database.syncMetadataDao().upsert(SyncMetadataEntity(TIMELINE_MONTH_SCOPE_PREFIX + timeBucket, 1))
        }
    }

    private suspend fun withDatabase(
        wrapTimelineDao: (TimelineDao) -> TimelineDao = { it },
        block: suspend Harness.() -> Unit
    ) {
        val tempDir = Files.createTempDirectory("timeline-skeleton").toFile()
        val database = Room.databaseBuilder<AppDatabase>(name = tempDir.resolve("test.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build()
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "test-key")
        }
        val timelineDao = wrapTimelineDao(database.timelineDao())
        val repository = TimelineMosaicCacheRepository(
            database = database,
            timelineDao = timelineDao,
            assetDao = database.assetDao(),
            serverConfigRepository = config,
            sessionStateRepository = SessionStateRepository()
        )
        try {
            Harness(database, repository, timelineDao, config).block()
        } finally {
            database.close()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun Harness.artifacts(
        timeBucket: String,
        group: TimelineGroupSize = TimelineGroupSize.MONTH
    ): TimelineMosaicBucketArtifacts {
        val assets = database.assetDao().getTimelineAssets(timeBucket)
        val fingerprint = orderedAssetsFingerprint(assets)
        val section = timelineMosaicSections(timeBucket, group, assets.map { it.toDomain("") }).single()
        val sectionKey = section.sectionKey
        val ranges = listOf(range(0, 1, 100f), range(1, 1, 200f))
        val records = ranges.map { range ->
            MosaicDisplayItemRecord(MosaicDisplayItemRecordKind.MOSAIC_FALLBACK_ROW, range.sourceStartIndex,
                range.sourceCount, range.height, assetIds = listOf(section.assets[range.sourceStartIndex].id))
        }
        val familiesKey = timelineMosaicFamiliesKey(families.normalizedMosaicFamilies())
        return TimelineMosaicBucketArtifacts(
            timeBucket = timeBucket,
            groupMode = group.apiValue,
            columnCount = COLUMNS,
            familiesKey = familiesKey,
            assignments = listOf(TimelineMosaicAssignmentArtifact(
                timeBucket, group.apiValue, sectionKey, COLUMNS, familiesKey, fingerprint, emptyList(), 1L
            )),
            displayCache = listOf(TimelineMosaicDisplayArtifact(
                timeBucket, group.apiValue, sectionKey, COLUMNS, familiesKey, fingerprint, request, records, 2, 302f, 1L
            )),
            sectionGeometry = listOf(
                TimelineMosaicSectionGeometryArtifact(
                    timeBucket = timeBucket,
                    groupMode = group.apiValue,
                    sectionKey = sectionKey,
                    columnCount = COLUMNS,
                    familiesKey = familiesKey,
                    assetFingerprint = fingerprint,
                    geometryRequest = request,
                    placeholderHeight = 302f,
                    displayItemCount = 2,
                    ranges = ranges,
                    updatedAt = 1L
                )
            ),
            bucketGeometry = TimelineMosaicBucketGeometryArtifact(
                timeBucket = timeBucket,
                groupMode = group.apiValue,
                columnCount = COLUMNS,
                familiesKey = familiesKey,
                assetFingerprint = fingerprint,
                geometryRequest = request,
                placeholderHeight = timelineBucketGeometryHeightForSectionHeights(group, listOf(302f), request.spacing),
                displayItemCount = 1,
                sectionManifest = listOf(TimelineMosaicSectionManifestEntry(sectionKey, 2)),
                groupingZoneId = timelineMosaicGroupingZoneId(group),
                updatedAt = 1L
            )
        )
    }

    private fun asset(id: String, aspectRatio: Float = 1f) = AssetEntity(
        id = id,
        type = "IMAGE",
        fileName = "$id.jpg",
        createdAt = "2026-01-01T00:00:00Z",
        isFavorite = false,
        stackCount = 1,
        aspectRatio = aspectRatio
    )

    private fun range(start: Int, count: Int, height: Float) =
        MosaicSectionGeometryRange(sourceStartIndex = start, sourceCount = count, height = height)

    private val families = MosaicTemplateFamily.defaultSet()
    private val request = TimelineMosaicGeometryRequest(400f, 1000f, GRID_SPACING_DP)

    @Test
    fun emptyPersistedReadsStayPendingUntilBucketObservationIsReady() = runTest(timeout = 15.seconds) {
        withDatabase {
            val observations = Channel<List<TimelineBucketEntity>>()
            val reads = SkeletonReadGate()
            val catalogVerification = MutableStateFlow(false)
            TimelineSkeletonStateTest().run {
                withColdSyncViewModel(
                    database = database,
                    viewConfig = ViewConfig(),
                    bucketObservations = flow { for (buckets in observations) emit(buckets) },
                    catalogVerification = catalogVerification,
                    wrapSessionRunner = reads::wrap
                ) { viewModel, _, _, _, _ ->
                    // Startup metrics can supersede the first read before it publishes an identity.
                    viewModel.requestPersistedBucketGeometryForCachedBuckets()
                    viewModel.timelineSkeleton.first { it.identity != null }
                    viewModel.requestPersistedBucketGeometryForCachedBuckets(onlyIfIdle = true).join()
                    val pending = viewModel.timelineSkeleton.value
                    val active = assertNotNull(pending.identity)
                    assertEquals(TimelineSkeletonLoadStatus.Loading, pending.status)
                    assertNull(viewModel.buildError.value)

                    observations.send(emptyList())
                    val unverified = viewModel.state.first { it.isSourceReady }
                    assertFalse(unverified.hasVerifiedCatalog)
                    viewModel.requestPersistedBucketGeometryForCachedBuckets().join()
                    assertEquals(TimelineSkeletonLoadStatus.Loading, viewModel.timelineSkeleton.value.status)

                    reads.paused.value = true
                    catalogVerification.value = true
                    reads.entered.await()
                    viewModel.state.first { it.hasVerifiedCatalog }
                    viewModel.publishPrecomputedMosaicResult(
                        result = groupedEmptyPrecompute(failedBucketIds = setOf("failed")),
                        primaryGroupSize = active.groupSize,
                        columnCount = active.columnCount,
                        families = families,
                        geometryRequest = active.geometryRequest
                    )
                    assertEquals(TimelineSkeletonLoadStatus.Loading, viewModel.timelineSkeleton.value.status)

                    reads.paused.value = false
                    viewModel.timelineSkeleton.first { it.status == TimelineSkeletonLoadStatus.Loaded }
                }
            }
        }
    }

    @Test
    fun catalogEstimateDoesNotCreateNavigablePagesOrRequireGeometry() = runTest {
        withDatabase {
            val observations = Channel<List<TimelineBucketEntity>>()
            val reads = SkeletonReadGate()
            val bucket = TimelineBucketEntity("2026-01", "January", count = 3, sortOrder = 0)
            TimelineSkeletonStateTest().run {
                withColdSyncViewModel(
                    database = database,
                    viewConfig = ViewConfig(),
                    bucketObservations = flow { for (buckets in observations) emit(buckets) },
                    catalogVerification = flowOf(true),
                    wrapSessionRunner = reads::wrap
                ) { viewModel, _, _, _, _ ->
                    viewModel.requestPersistedBucketGeometryForCachedBuckets().join()
                    reads.paused.value = true
                    observations.send(listOf(bucket))
                    reads.entered.await()
                    val observed = viewModel.state.first { it.isSourceReady && it.hasPendingMonths }
                    assertTrue(observed.buckets.isEmpty())
                    assertEquals(0, observed.pageIndex.totalPages)
                    assertNull(viewModel.assetsForRender(bucket.timeBucket))
                    reads.paused.value = false
                    viewModel.timelineSkeleton.first { it.status == TimelineSkeletonLoadStatus.Loaded }
                    assertEquals(0, viewModel.state.value.pageIndex.totalPages)
                }
            }
        }
    }

    private class SkeletonReadGate {
        val paused = MutableStateFlow(false)
        val entered = CompletableDeferred<Unit>()

        fun wrap(runner: SessionOperationRunner): SessionOperationRunner =
            object : SessionOperationRunner by runner {
                override suspend fun <T> runForStamp(stamp: SessionOperationStamp, block: suspend () -> T): T {
                    if (paused.value) {
                        entered.complete(Unit)
                        paused.first { !it }
                    }
                    return runner.runForStamp(stamp, block)
                }
            }
    }

    private fun groupedEmptyPrecompute(failedBucketIds: Set<String> = emptySet()) =
        TimelineMosaicPrecomputeResult(
            successfulBucketIds = emptySet(),
            failedBucketIds = failedBucketIds,
            bucketGeometrySummariesByGroup = TimelineGroupSize.entries.associateWith { emptyList() },
            sectionGeometrySummariesByGroup = TimelineGroupSize.entries.associateWith { emptyList() },
            bucketSkeletonsByGroup = TimelineGroupSize.entries.associateWith { emptyMap() }
        )

    private companion object {
        const val COLUMNS = 4
        val MOSAIC_TABLES = listOf(
            "timeline_mosaic_assignments",
            "timeline_mosaic_display_cache",
            "timeline_mosaic_geometry",
            "timeline_bucket_geometry"
        )
    }
}
