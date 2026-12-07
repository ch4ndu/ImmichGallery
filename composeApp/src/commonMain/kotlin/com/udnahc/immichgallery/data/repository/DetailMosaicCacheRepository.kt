package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.local.dao.DetailMosaicCacheDao
import com.udnahc.immichgallery.data.local.entity.DetailMosaicAggregateGeometryEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicDisplayCacheEntity
import com.udnahc.immichgallery.data.local.entity.DetailMosaicSectionGeometryEntity
import com.udnahc.immichgallery.domain.model.DetailMosaicAggregateGeometryEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifacts
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifactsUpsert
import com.udnahc.immichgallery.domain.model.DetailMosaicAssignmentEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheLookup
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.DetailMosaicSectionGeometryEntry
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.MosaicBandAssignmentDto
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.domain.model.toDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class DetailMosaicCacheRepository(
    private val detailMosaicCacheDao: DetailMosaicCacheDao,
    private val sessionStateRepository: SessionStateRepository
) {
    suspend fun getArtifacts(
        lookup: DetailMosaicCacheLookup,
        geometryVersion: Int,
        expectedOwnerFingerprint: String? = null
    ): DetailMosaicArtifacts =
        withContext(Dispatchers.IO) {
            val rows = getArtifactsSnapshot(lookup, geometryVersion, expectedOwnerFingerprint)
            DetailMosaicArtifacts(
                assignments = rows.assignments.mapNotNull { it.toAssignmentDomainOrNull() },
                displayCache = rows.displayCache.mapNotNull { it.toDomainOrNull() },
                sectionGeometry = rows.sectionGeometry.mapNotNull { it.toSectionGeometryDomainOrNull() },
                aggregateGeometry = rows.aggregateGeometry?.toAggregateGeometryDomainOrNull()
            )
        }

    suspend fun getAssignments(lookup: DetailMosaicCacheLookup): List<DetailMosaicAssignmentEntry> =
        withContext(Dispatchers.IO) {
            detailMosaicCacheDao.getAssignments(
                ownerType = lookup.ownerType.name,
                ownerId = lookup.ownerId,
                groupSize = lookup.groupSize.name,
                columnCount = lookup.columnCount,
                familiesKey = lookup.familiesKey
            ).mapNotNull { entity -> entity.toAssignmentDomainOrNull() }
        }

    suspend fun getDisplayCache(lookup: DetailMosaicCacheLookup): List<DetailMosaicCacheEntry> =
        withContext(Dispatchers.IO) {
            detailMosaicCacheDao.getDisplayCache(
                ownerType = lookup.ownerType.name,
                ownerId = lookup.ownerId,
                groupSize = lookup.groupSize.name,
                columnCount = lookup.columnCount,
                familiesKey = lookup.familiesKey,
                availableWidthKey = lookup.availableWidthKey,
                cellHeightKey = lookup.cellHeightKey,
                maxRowHeightKey = lookup.maxRowHeightKey,
                spacingKey = lookup.spacingKey,
                displayVersion = lookup.displayVersion
            ).mapNotNull { entity -> entity.toDomainOrNull() }
        }

    suspend fun getSectionGeometry(
        lookup: DetailMosaicCacheLookup,
        geometryVersion: Int
    ): List<DetailMosaicSectionGeometryEntry> =
        withContext(Dispatchers.IO) {
            detailMosaicCacheDao.getSectionGeometry(
                ownerType = lookup.ownerType.name,
                ownerId = lookup.ownerId,
                groupSize = lookup.groupSize.name,
                columnCount = lookup.columnCount,
                familiesKey = lookup.familiesKey,
                availableWidthKey = lookup.availableWidthKey,
                cellHeightKey = lookup.cellHeightKey,
                maxRowHeightKey = lookup.maxRowHeightKey,
                spacingKey = lookup.spacingKey,
                geometryVersion = geometryVersion
            ).mapNotNull { entity -> entity.toSectionGeometryDomainOrNull() }
        }

    suspend fun getAggregateGeometry(
        lookup: DetailMosaicCacheLookup,
        geometryVersion: Int,
        expectedOwnerFingerprint: String? = null
    ): DetailMosaicAggregateGeometryEntry? {
        if (expectedOwnerFingerprint == null) return null
        return withContext(Dispatchers.IO) {
            detailMosaicCacheDao.getAggregateGeometry(
                ownerType = lookup.ownerType.name,
                ownerId = lookup.ownerId,
                groupSize = lookup.groupSize.name,
                columnCount = lookup.columnCount,
                familiesKey = lookup.familiesKey,
                availableWidthKey = lookup.availableWidthKey,
                cellHeightKey = lookup.cellHeightKey,
                maxRowHeightKey = lookup.maxRowHeightKey,
                spacingKey = lookup.spacingKey,
                geometryVersion = geometryVersion,
                assetFingerprint = expectedOwnerFingerprint
            )?.toAggregateGeometryDomainOrNull()
        }
    }

    private suspend fun getArtifactsSnapshot(
        lookup: DetailMosaicCacheLookup,
        geometryVersion: Int,
        expectedOwnerFingerprint: String?
    ) = detailMosaicCacheDao.getArtifactsSnapshot(
        ownerType = lookup.ownerType.name,
        ownerId = lookup.ownerId,
        groupSize = lookup.groupSize.name,
        columnCount = lookup.columnCount,
        familiesKey = lookup.familiesKey,
        availableWidthKey = lookup.availableWidthKey,
        cellHeightKey = lookup.cellHeightKey,
        maxRowHeightKey = lookup.maxRowHeightKey,
        spacingKey = lookup.spacingKey,
        displayVersion = lookup.displayVersion,
        geometryVersion = geometryVersion,
        assetFingerprint = expectedOwnerFingerprint
    )

    suspend fun upsertAssignments(entries: List<DetailMosaicAssignmentEntry>) {
        if (entries.isEmpty()) return
        commit {
            detailMosaicCacheDao.upsertAssignments(entries.map { it.toEntity() })
        }
    }

    suspend fun upsertDisplayCache(entry: DetailMosaicCacheEntry) {
        commit {
            detailMosaicCacheDao.upsertDisplayCache(listOf(entry.toEntity()))
        }
    }

    suspend fun upsertSectionGeometry(entries: List<DetailMosaicSectionGeometryEntry>) {
        if (entries.isEmpty()) return
        commit {
            detailMosaicCacheDao.upsertSectionGeometry(entries.map { it.toEntity() })
        }
    }

    suspend fun upsertAggregateGeometry(entry: DetailMosaicAggregateGeometryEntry) {
        commit {
            detailMosaicCacheDao.upsertAggregateGeometry(entry.toEntity())
        }
    }

    suspend fun upsertArtifacts(artifacts: DetailMosaicArtifactsUpsert) {
        commit {
            detailMosaicCacheDao.upsertArtifacts(
                assignments = artifacts.assignments.map { it.toEntity() },
                displayCache = artifacts.displayCache.map { it.toEntity() },
                sectionGeometry = artifacts.sectionGeometry.map { it.toEntity() },
                aggregateGeometry = artifacts.aggregateGeometry?.toEntity()
            )
        }
    }

    suspend fun clearOwnerCache(
        ownerType: DetailMosaicCacheOwnerType,
        ownerId: String
    ) {
        commit {
            detailMosaicCacheDao.clearOwnerCache(ownerType.name, ownerId)
        }
    }

    suspend fun clearAll() {
        commit {
            detailMosaicCacheDao.clearAllArtifacts()
        }
    }

    internal suspend fun clearAllForSessionMutation() {
        withContext(Dispatchers.IO) {
            detailMosaicCacheDao.clearAllArtifacts()
        }
    }

    private suspend fun <T> commit(block: suspend () -> T): T =
        sessionStateRepository.withOperation { token ->
            sessionStateRepository.withCommit(token) {
                withContext(Dispatchers.IO) { block() }
            }
        }
}

private fun DetailMosaicAssignmentEntity.toAssignmentDomainOrNull(): DetailMosaicAssignmentEntry? {
    val ownerType =
        DetailMosaicCacheOwnerType.entries.firstOrNull { it.name == ownerType } ?: return null
    val parsedGroupSize = runCatching { GroupSize.valueOf(groupSize) }.getOrNull() ?: return null
    val assignments = runCatching {
        json.decodeFromString<List<MosaicBandAssignmentDto>>(assignmentsJson).map { it.toDomain() }
    }.getOrNull() ?: return null
    return DetailMosaicAssignmentEntry(
        ownerType = ownerType,
        ownerId = ownerId,
        groupSize = parsedGroupSize,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        assignments = assignments,
        updatedAt = updatedAt
    )
}

private fun DetailMosaicDisplayCacheEntity.toDomainOrNull(): DetailMosaicCacheEntry? {
    val ownerType =
        DetailMosaicCacheOwnerType.entries.firstOrNull { it.name == ownerType } ?: return null
    val parsedGroupSize = runCatching { GroupSize.valueOf(groupSize) }.getOrNull() ?: return null
    val displayRecords = runCatching {
        json.decodeFromString<List<MosaicDisplayItemRecord>>(itemsJson)
    }.getOrNull() ?: return null
    return DetailMosaicCacheEntry(
        ownerType = ownerType,
        ownerId = ownerId,
        groupSize = parsedGroupSize,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        displayVersion = displayVersion,
        displayRecords = displayRecords,
        displayItemCount = displayItemCount,
        placeholderHeight = placeholderHeight,
        updatedAt = updatedAt
    )
}

private fun DetailMosaicSectionGeometryEntity.toSectionGeometryDomainOrNull(): DetailMosaicSectionGeometryEntry? {
    val ownerType =
        DetailMosaicCacheOwnerType.entries.firstOrNull { it.name == ownerType } ?: return null
    val parsedGroupSize = runCatching { GroupSize.valueOf(groupSize) }.getOrNull() ?: return null
    val ranges = if (geometryRangesJson.isEmpty()) {
        emptyList()
    } else {
        runCatching { json.decodeFromString<List<MosaicSectionGeometryRange>>(geometryRangesJson) }
            .getOrNull() ?: return null
    }
    return DetailMosaicSectionGeometryEntry(
        ownerType = ownerType,
        ownerId = ownerId,
        groupSize = parsedGroupSize,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        geometryVersion = geometryVersion,
        placeholderHeight = placeholderHeight,
        displayItemCount = displayItemCount,
        ranges = ranges,
        updatedAt = updatedAt
    )
}

private fun DetailMosaicAggregateGeometryEntity.toAggregateGeometryDomainOrNull(): DetailMosaicAggregateGeometryEntry? {
    val ownerType =
        DetailMosaicCacheOwnerType.entries.firstOrNull { it.name == ownerType } ?: return null
    val parsedGroupSize = runCatching { GroupSize.valueOf(groupSize) }.getOrNull() ?: return null
    return DetailMosaicAggregateGeometryEntry(
        ownerType = ownerType,
        ownerId = ownerId,
        groupSize = parsedGroupSize,
        columnCount = columnCount,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        geometryVersion = geometryVersion,
        placeholderHeight = placeholderHeight,
        displayItemCount = displayItemCount,
        updatedAt = updatedAt
    )
}

private fun DetailMosaicAssignmentEntry.toEntity(): DetailMosaicAssignmentEntity =
    DetailMosaicAssignmentEntity(
        ownerType = ownerType.name,
        ownerId = ownerId,
        groupSize = groupSize.name,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        assignmentsJson = json.encodeToString(assignments.map { it.toDto() }),
        updatedAt = updatedAt
    )

private fun DetailMosaicCacheEntry.toEntity(): DetailMosaicDisplayCacheEntity =
    DetailMosaicDisplayCacheEntity(
        ownerType = ownerType.name,
        ownerId = ownerId,
        groupSize = groupSize.name,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        displayVersion = displayVersion,
        itemsJson = json.encodeToString(displayRecords),
        displayItemCount = displayItemCount,
        placeholderHeight = placeholderHeight,
        updatedAt = updatedAt
    )

private fun DetailMosaicSectionGeometryEntry.toEntity(): DetailMosaicSectionGeometryEntity =
    DetailMosaicSectionGeometryEntity(
        ownerType = ownerType.name,
        ownerId = ownerId,
        groupSize = groupSize.name,
        columnCount = columnCount,
        sectionIndex = sectionIndex,
        sectionKey = sectionKey,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        geometryVersion = geometryVersion,
        placeholderHeight = placeholderHeight,
        displayItemCount = displayItemCount,
        geometryRangesJson = json.encodeToString(ranges),
        updatedAt = updatedAt
    )

private fun DetailMosaicAggregateGeometryEntry.toEntity(): DetailMosaicAggregateGeometryEntity =
    DetailMosaicAggregateGeometryEntity(
        ownerType = ownerType.name,
        ownerId = ownerId,
        groupSize = groupSize.name,
        columnCount = columnCount,
        familiesKey = familiesKey,
        assetFingerprint = assetFingerprint,
        availableWidthKey = availableWidthKey,
        cellHeightKey = cellHeightKey,
        maxRowHeightKey = maxRowHeightKey,
        spacingKey = spacingKey,
        geometryVersion = geometryVersion,
        placeholderHeight = placeholderHeight,
        displayItemCount = displayItemCount,
        updatedAt = updatedAt
    )

private val json = Json {
    ignoreUnknownKeys = true
}
