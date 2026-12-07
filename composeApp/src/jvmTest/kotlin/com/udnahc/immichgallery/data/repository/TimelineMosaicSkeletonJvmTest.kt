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
import com.udnahc.immichgallery.data.local.dao.TimelineDao
import com.udnahc.immichgallery.data.local.entity.TimelineMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecordKind
import com.udnahc.immichgallery.domain.model.TimelineMosaicAssignmentArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicDisplayArtifact
import com.udnahc.immichgallery.domain.model.timelineBucketGeometryHeightForSectionHeights
import com.udnahc.immichgallery.domain.model.timelineMosaicGroupingZoneId
import com.udnahc.immichgallery.domain.model.timelineMosaicSections
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketArtifacts
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketGeometryArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometryRequest
import com.udnahc.immichgallery.domain.model.TimelineMosaicSectionGeometryArtifact
import com.udnahc.immichgallery.domain.model.TimelineMosaicSectionManifestEntry
import com.udnahc.immichgallery.domain.model.normalizedMosaicFamilies
import com.udnahc.immichgallery.domain.model.timelineMosaicFamiliesKey
import com.udnahc.immichgallery.test.TestSettings
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(listOf(asset("a", aspectRatio = 2f)))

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
            suspend fun assertRemaining(expected: List<String>) = database.useReaderConnection { reader ->
                for (table in listOf("timeline_mosaic_assignments", "timeline_mosaic_display_cache",
                    "timeline_mosaic_geometry", "timeline_bucket_geometry")) {
                    val remaining = reader.usePrepared("SELECT timeBucket FROM $table") { statement ->
                        buildList { while (statement.step()) add(statement.getText(0)) }
                    }
                    assertEquals(expected.toSet(), remaining.toSet(), table)
                }
            }
            populate()
            // Fail on a later chunk/table, after earlier deletes would otherwise have committed.
            database.useWriterConnection { writer ->
                writer.execSQL("""CREATE TRIGGER reject_clear BEFORE DELETE ON timeline_bucket_geometry
                    WHEN OLD.timeBucket = 'bucket-500' BEGIN SELECT RAISE(ABORT, 'test rollback'); END""")
            }
            val selected = ids.dropLast(1).toSet()
            assertFails { repository.clearBuckets(selected) }
            assertRemaining(ids)
            assertFails { repository.clearAllForSessionMutation() }
            assertRemaining(ids)
            database.useWriterConnection { it.execSQL("DROP TRIGGER reject_clear") }
            repository.clearBuckets(selected)
            assertRemaining(listOf(ids.last()))
            populate()
            repository.clearAllForSessionMutation()
            assertRemaining(emptyList())
        }
    }

    private class Harness(
        val database: AppDatabase,
        val repository: TimelineMosaicCacheRepository
    ) {
        suspend fun seedBucket(timeBucket: String, assets: List<AssetEntity>) {
            database.assetDao().upsertAssetsRefreshingTimelineSnapshots(assets)
            database.timelineDao().replaceBucketRefs(
                timeBucket,
                assets.mapIndexed { index, asset -> TimelineAssetCrossRef(timeBucket, asset.id, index) }
            )
            database.assetDao().refreshTimelineBucketSnapshots(listOf(timeBucket))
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
            .addMigrations(MIGRATION_1_2)
            .build()
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "test-key")
        }
        val repository = TimelineMosaicCacheRepository(
            database = database,
            timelineDao = wrapTimelineDao(database.timelineDao()),
            assetDao = database.assetDao(),
            serverConfigRepository = config,
            sessionStateRepository = SessionStateRepository()
        )
        try {
            Harness(database, repository).block()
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

    private companion object {
        const val COLUMNS = 4
    }
}
