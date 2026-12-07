package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.local.dao.DetailMosaicCacheDao
import com.udnahc.immichgallery.data.local.entity.DetailMosaicAggregateGeometryEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicDisplayCacheEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicSectionGeometryEntity
import com.udnahc.immichgallery.domain.model.DetailMosaicAggregateGeometryEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifactsUpsert
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheLookup
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecordKind
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DetailMosaicCacheRepositoryTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun artifactReadsSelectTheOwnerFingerprintAndPreserveGroupRowsAfterALateWrite() = runTest {
        val lookup = defaultLookup()
        val fallback = MosaicDisplayItemRecord(
            kind = MosaicDisplayItemRecordKind.MOSAIC_FALLBACK_ROW,
            sourceStartIndex = 0,
            sourceCount = 1,
            height = 100f,
            assetIds = listOf("asset-1")
        )
        val ranges = listOf(MosaicSectionGeometryRange(0, 1, 100f))
        val display = displayCacheEntity(0, "s0", json.encodeToString(listOf(fallback)))
        val assignment = DetailMosaicAssignmentEntity(
            ownerType = display.ownerType,
            ownerId = display.ownerId,
            groupSize = display.groupSize,
            columnCount = display.columnCount,
            sectionIndex = display.sectionIndex,
            sectionKey = display.sectionKey,
            familiesKey = display.familiesKey,
            assetFingerprint = display.assetFingerprint,
            assignmentsJson = "[]",
            updatedAt = display.updatedAt
        )
        val dao = FakeDetailMosaicCacheDao(
            assignmentRows = listOf(assignment),
            displayCacheRows = listOf(display),
            sectionGeometryRows = listOf(sectionGeometryEntity(0, "s0", json.encodeToString(ranges)))
        )
        val repository = DetailMosaicCacheRepository(dao, SessionStateRepository())
        val older = aggregateGeometryEntry(lookup, "older-owner")
        val current = older.copy(assetFingerprint = "current-owner", placeholderHeight = 240f, updatedAt = 2L)
        val lateOlder = older.copy(updatedAt = 3L)
        for (aggregate in listOf(older, current, lateOlder)) {
            repository.upsertArtifacts(DetailMosaicArtifactsUpsert(aggregateGeometry = aggregate))
        }

        val exact = repository.getArtifacts(lookup, 1, expectedOwnerFingerprint = current.assetFingerprint)
        val omitted = repository.getArtifacts(lookup, 1)
        assertEquals(current, exact.aggregateGeometry)
        assertNull(omitted.aggregateGeometry)
        assertNull(repository.getAggregateGeometry(lookup, 1))
        assertEquals(listOf(current.assetFingerprint), dao.aggregateReads)

        val missing = repository.getArtifacts(lookup, 1, expectedOwnerFingerprint = "unknown-owner")
        assertNull(missing.aggregateGeometry)
        assertEquals(lateOlder, repository.getAggregateGeometry(lookup, 1, older.assetFingerprint))
        for (artifacts in listOf(exact, omitted, missing)) {
            assertEquals(display.assetFingerprint, artifacts.assignments.single().assetFingerprint)
            assertEquals(listOf(fallback), artifacts.displayCache.single().displayRecords)
            assertEquals(ranges, artifacts.sectionGeometry.single().ranges)
        }
    }

    @Test
    fun aggregateLookupReadsOnlyTheRequestedFingerprintAndSkipsGroupTables() = runTest {
        val lookup = defaultLookup()
        val dao = FakeDetailMosaicCacheDao()
        val repository = DetailMosaicCacheRepository(dao, SessionStateRepository())
        val current = aggregateGeometryEntry(lookup, "current-owner")
        val older = current.copy(assetFingerprint = "older-owner", placeholderHeight = 240f)
        repository.upsertAggregateGeometry(current)
        repository.upsertAggregateGeometry(older)

        assertNull(repository.getAggregateGeometry(lookup, 1))
        assertEquals(current, repository.getAggregateGeometry(lookup, 1, current.assetFingerprint))
        assertNull(repository.getAggregateGeometry(lookup, 1, "missing-owner"))
        assertEquals(older, repository.getAggregateGeometry(lookup, 1, older.assetFingerprint))
        assertEquals(listOf("current-owner", "missing-owner", "older-owner"), dao.aggregateReads)
        assertEquals(0, dao.groupArtifactReads)
    }

    @Test
    fun getDisplayCacheSkipsMalformedJsonRowAndRetainsValidSiblingRows() = runTest {
        val validItemsJson = json.encodeToString(
            listOf(
                MosaicDisplayItemRecord(
                    kind = MosaicDisplayItemRecordKind.MOSAIC_FALLBACK_ROW,
                    sourceStartIndex = 0,
                    sourceCount = 1,
                    height = 120f,
                    assetIds = listOf("asset-1")
                )
            )
        )
        val dao = FakeDetailMosaicCacheDao(
            displayCacheRows = listOf(
                displayCacheEntity(sectionIndex = 0, sectionKey = "s0", itemsJson = validItemsJson),
                displayCacheEntity(sectionIndex = 1, sectionKey = "s1", itemsJson = "{not-valid-json"),
                displayCacheEntity(sectionIndex = 2, sectionKey = "s2", itemsJson = validItemsJson)
            )
        )
        val repository = DetailMosaicCacheRepository(dao, SessionStateRepository())

        val entries = repository.getDisplayCache(defaultLookup())

        assertEquals(listOf("s0", "s2"), entries.map { it.sectionKey })
        assertEquals(listOf(1, 1), entries.map { it.displayRecords.size })
    }

    @Test
    fun getSectionGeometrySkipsMalformedNonEmptyJsonWhilePreservingEmptyJsonCompatibility() = runTest {
        val validRangesJson = json.encodeToString(
            listOf(
                MosaicSectionGeometryRange(
                    sourceStartIndex = 0,
                    sourceCount = 2,
                    height = 120f
                )
            )
        )
        val dao = FakeDetailMosaicCacheDao(
            sectionGeometryRows = listOf(
                sectionGeometryEntity(sectionIndex = 0, sectionKey = "valid", geometryRangesJson = validRangesJson),
                sectionGeometryEntity(sectionIndex = 1, sectionKey = "empty", geometryRangesJson = ""),
                sectionGeometryEntity(sectionIndex = 2, sectionKey = "corrupt", geometryRangesJson = "[broken")
            )
        )
        val repository = DetailMosaicCacheRepository(dao, SessionStateRepository())

        val entries = repository.getSectionGeometry(defaultLookup(), geometryVersion = 1)

        assertEquals(listOf("valid", "empty"), entries.map { it.sectionKey })
        assertEquals(1, entries[0].ranges.size)
        assertEquals(emptyList(), entries[1].ranges)
    }

    private fun defaultLookup(): DetailMosaicCacheLookup =
        DetailMosaicCacheLookup(
            ownerType = DetailMosaicCacheOwnerType.ALBUM,
            ownerId = "album-1",
            groupSize = GroupSize.MONTH,
            columnCount = 5,
            familiesKey = "2,3",
            availableWidthKey = 400,
            cellHeightKey = 8000,
            maxRowHeightKey = 24000,
            spacingKey = 200,
            displayVersion = 1
        )

    private fun aggregateGeometryEntry(
        lookup: DetailMosaicCacheLookup,
        assetFingerprint: String
    ): DetailMosaicAggregateGeometryEntry =
        DetailMosaicAggregateGeometryEntry(
            ownerType = lookup.ownerType,
            ownerId = lookup.ownerId,
            groupSize = lookup.groupSize,
            columnCount = lookup.columnCount,
            familiesKey = lookup.familiesKey,
            assetFingerprint = assetFingerprint,
            availableWidthKey = lookup.availableWidthKey,
            cellHeightKey = lookup.cellHeightKey,
            maxRowHeightKey = lookup.maxRowHeightKey,
            spacingKey = lookup.spacingKey,
            geometryVersion = 1,
            placeholderHeight = 100f,
            displayItemCount = 1,
            updatedAt = 1L
        )

    private fun displayCacheEntity(
        sectionIndex: Int,
        sectionKey: String,
        itemsJson: String
    ): DetailMosaicDisplayCacheEntity =
        DetailMosaicDisplayCacheEntity(
            ownerType = DetailMosaicCacheOwnerType.ALBUM.name,
            ownerId = "album-1",
            groupSize = GroupSize.MONTH.name,
            columnCount = 5,
            sectionIndex = sectionIndex,
            sectionKey = sectionKey,
            familiesKey = "2,3",
            assetFingerprint = "fp-$sectionKey",
            availableWidthKey = 400,
            cellHeightKey = 8000,
            maxRowHeightKey = 24000,
            spacingKey = 200,
            displayVersion = 1,
            itemsJson = itemsJson,
            displayItemCount = 1,
            placeholderHeight = 100f,
            updatedAt = 1L
        )

    private fun sectionGeometryEntity(
        sectionIndex: Int,
        sectionKey: String,
        geometryRangesJson: String
    ): DetailMosaicSectionGeometryEntity =
        DetailMosaicSectionGeometryEntity(
            ownerType = DetailMosaicCacheOwnerType.ALBUM.name,
            ownerId = "album-1",
            groupSize = GroupSize.MONTH.name,
            columnCount = 5,
            sectionIndex = sectionIndex,
            sectionKey = sectionKey,
            familiesKey = "2,3",
            assetFingerprint = "fp-$sectionKey",
            availableWidthKey = 400,
            cellHeightKey = 8000,
            maxRowHeightKey = 24000,
            spacingKey = 200,
            geometryVersion = 1,
            placeholderHeight = 100f,
            displayItemCount = 1,
            geometryRangesJson = geometryRangesJson,
            updatedAt = 1L
        )

    private class FakeDetailMosaicCacheDao(
        private var assignmentRows: List<DetailMosaicAssignmentEntity> = emptyList(),
        private var displayCacheRows: List<DetailMosaicDisplayCacheEntity> = emptyList(),
        private var sectionGeometryRows: List<DetailMosaicSectionGeometryEntity> = emptyList()
    ) : DetailMosaicCacheDao {
        private val aggregatesByFingerprint = mutableMapOf<String, DetailMosaicAggregateGeometryEntity>()
        val aggregateReads = mutableListOf<String>()
        var groupArtifactReads = 0
            private set

        override suspend fun getAssignments(
            ownerType: String,
            ownerId: String,
            groupSize: String,
            columnCount: Int,
            familiesKey: String
        ): List<DetailMosaicAssignmentEntity> {
            groupArtifactReads++
            return assignmentRows
        }

        override suspend fun getDisplayCache(
            ownerType: String,
            ownerId: String,
            groupSize: String,
            columnCount: Int,
            familiesKey: String,
            availableWidthKey: Int,
            cellHeightKey: Int,
            maxRowHeightKey: Int,
            spacingKey: Int,
            displayVersion: Int
        ): List<DetailMosaicDisplayCacheEntity> {
            groupArtifactReads++
            return displayCacheRows
        }

        override suspend fun getSectionGeometry(
            ownerType: String,
            ownerId: String,
            groupSize: String,
            columnCount: Int,
            familiesKey: String,
            availableWidthKey: Int,
            cellHeightKey: Int,
            maxRowHeightKey: Int,
            spacingKey: Int,
            geometryVersion: Int
        ): List<DetailMosaicSectionGeometryEntity> {
            groupArtifactReads++
            return sectionGeometryRows
        }

        override suspend fun getAggregateGeometry(
            ownerType: String,
            ownerId: String,
            groupSize: String,
            columnCount: Int,
            familiesKey: String,
            availableWidthKey: Int,
            cellHeightKey: Int,
            maxRowHeightKey: Int,
            spacingKey: Int,
            geometryVersion: Int,
            assetFingerprint: String
        ): DetailMosaicAggregateGeometryEntity? {
            aggregateReads.add(assetFingerprint)
            return aggregatesByFingerprint[assetFingerprint]
        }

        override suspend fun upsertAssignments(rows: List<DetailMosaicAssignmentEntity>) = Unit
        override suspend fun upsertDisplayCache(rows: List<DetailMosaicDisplayCacheEntity>) = Unit
        override suspend fun upsertSectionGeometry(rows: List<DetailMosaicSectionGeometryEntity>) = Unit
        override suspend fun upsertAggregateGeometry(row: DetailMosaicAggregateGeometryEntity) {
            aggregatesByFingerprint[row.assetFingerprint] = row
        }

        override suspend fun clearOwnerDisplayCache(ownerType: String, ownerId: String) {
            displayCacheRows = displayCacheRows.filterNot { it.ownerType == ownerType && it.ownerId == ownerId }
        }

        override suspend fun clearOwnerAssignments(ownerType: String, ownerId: String) {
            assignmentRows = assignmentRows.filterNot { it.ownerType == ownerType && it.ownerId == ownerId }
        }

        override suspend fun clearOwnerSectionGeometry(ownerType: String, ownerId: String) {
            sectionGeometryRows = sectionGeometryRows.filterNot { it.ownerType == ownerType && it.ownerId == ownerId }
        }

        override suspend fun clearOwnerAggregateGeometry(ownerType: String, ownerId: String) {
            aggregatesByFingerprint.entries.removeAll { (_, row) -> row.ownerType == ownerType && row.ownerId == ownerId }
        }

        override suspend fun clearOwnerDisplayCaches(ownerType: String, ownerIds: List<String>) = Unit
        override suspend fun clearOwnerAssignmentsForOwners(ownerType: String, ownerIds: List<String>) = Unit
        override suspend fun clearOwnerSectionGeometryForOwners(ownerType: String, ownerIds: List<String>) = Unit
        override suspend fun clearOwnerAggregateGeometryForOwners(ownerType: String, ownerIds: List<String>) = Unit
        override suspend fun clearAllDisplayCache() = Unit
        override suspend fun clearAllAssignments() = Unit
        override suspend fun clearAllSectionGeometry() = Unit
        override suspend fun clearAllAggregateGeometry() = Unit
    }
}
