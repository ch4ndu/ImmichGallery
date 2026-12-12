package com.udnahc.immichgallery.ui.screen.timeline

import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.ui.component.PhotoOverlayInitialIndexResolution
import com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus
import kotlin.math.abs

internal sealed interface TimelinePagerPageKey {
    data class MaterializedAsset(val assetId: String) : TimelinePagerPageKey

    data class UnresolvedBucketOffset(
        val timeBucket: String,
        val localOffset: Int
    ) : TimelinePagerPageKey
}

internal sealed interface TimelinePagerAnchor {
    val timeBucket: String
    val localOffset: Int
    val pageIndex: Int

    data class Materialized(
        val assetId: String,
        override val timeBucket: String,
        override val localOffset: Int,
        override val pageIndex: Int
    ) : TimelinePagerAnchor

    data class Unresolved(
        override val timeBucket: String,
        override val localOffset: Int,
        override val pageIndex: Int
    ) : TimelinePagerAnchor
}

internal sealed interface TimelinePagerAnchorResolution {
    data class Found(
        val pageIndex: Int,
        val anchor: TimelinePagerAnchor.Materialized
    ) : TimelinePagerAnchorResolution

    data class Pending(
        val anchor: TimelinePagerAnchor
    ) : TimelinePagerAnchorResolution {
        val timeBucket: String get() = anchor.timeBucket
        val pageIndex: Int get() = anchor.pageIndex
    }

    data object Empty : TimelinePagerAnchorResolution
}

internal data class TimelinePagerProjectionKey(
    val bucketIds: List<String>,
    val pageIndex: com.udnahc.immichgallery.domain.model.TimelinePageIndex
)

internal data class TimelineOverlayInitialIndexKey(
    val projectionKey: TimelinePagerProjectionKey,
    val isSourceReady: Boolean,
    val isLoading: Boolean,
    val hasPendingMonths: Boolean
)

internal fun timelineOverlayInitialIndexResolution(
    index: Int?,
    sourcePending: Boolean
): PhotoOverlayInitialIndexResolution = when {
    index != null -> PhotoOverlayInitialIndexResolution.Found(index)
    sourcePending -> PhotoOverlayInitialIndexResolution.Pending
    else -> PhotoOverlayInitialIndexResolution.Absent
}

internal fun timelineOverlaySourcePending(
    isSourceReady: Boolean,
    isLoading: Boolean,
    hasBuckets: Boolean,
    totalPages: Int
): Boolean = !isSourceReady || isLoading || (hasBuckets && totalPages == 0)

internal fun timelinePagerProjectionKey(
    state: TimelineOverlayState
): TimelinePagerProjectionKey = TimelinePagerProjectionKey(
    bucketIds = state.buckets.map { it.timeBucket },
    pageIndex = state.pageIndex
)

internal fun timelineOverlayInitialIndexKey(state: TimelineState): TimelineOverlayInitialIndexKey =
    TimelineOverlayInitialIndexKey(
        projectionKey = timelinePagerProjectionKey(
            TimelineOverlayState(pageIndex = state.pageIndex, buckets = state.buckets)
        ),
        isSourceReady = state.isSourceReady,
        isLoading = state.isLoading,
        hasPendingMonths = state.hasPendingMonths
    )

internal fun timelinePagerCanRetry(status: SlideshowCandidateStatus?): Boolean =
    status == SlideshowCandidateStatus.CACHE_UNAVAILABLE || status == SlideshowCandidateStatus.FAILED

// The mutable bucket cache can advance before Compose receives the new page index.
// An asset can supply a pager key only at its projected position.
internal fun TimelineOverlayState.projectedAsset(page: Int, asset: Asset?): Asset? =
    asset?.takeIf { pageIndex.loadedAssetPageIndexes[it.id] == page }

internal fun timelinePagerPageKey(
    page: Int,
    state: TimelineOverlayState,
    assetProvider: (String) -> List<Asset>?
): TimelinePagerPageKey {
    val location = timelinePagerPageLocation(page, state)
        ?: return TimelinePagerPageKey.UnresolvedBucketOffset("missing", page)
    val asset = state.projectedAsset(page, assetProvider(location.timeBucket)?.getOrNull(location.localOffset))
    return if (asset != null) {
        TimelinePagerPageKey.MaterializedAsset(asset.id)
    } else {
        TimelinePagerPageKey.UnresolvedBucketOffset(
            timeBucket = location.timeBucket,
            localOffset = location.localOffset
        )
    }
}

internal fun TimelinePagerPageKey.toSaveablePagerKey(): String = when (this) {
    is TimelinePagerPageKey.MaterializedAsset -> "asset:$assetId"
    is TimelinePagerPageKey.UnresolvedBucketOffset ->
        "bucket:${timeBucket.length}:$timeBucket:$localOffset"
}

internal fun captureTimelinePagerAnchor(
    page: Int,
    state: TimelineOverlayState,
    assetProvider: (String) -> List<Asset>?
): TimelinePagerAnchor? {
    val location = timelinePagerPageLocation(page, state) ?: return null
    val asset = state.projectedAsset(page, assetProvider(location.timeBucket)?.getOrNull(location.localOffset))
    return if (asset != null) {
        TimelinePagerAnchor.Materialized(
            assetId = asset.id,
            timeBucket = location.timeBucket,
            localOffset = location.localOffset,
            pageIndex = page
        )
    } else {
        TimelinePagerAnchor.Unresolved(
            timeBucket = location.timeBucket,
            localOffset = location.localOffset,
            pageIndex = page
        )
    }
}

internal fun reconcileTimelinePagerAnchor(
    anchor: TimelinePagerAnchor,
    state: TimelineOverlayState,
    assetProvider: (String) -> List<Asset>?,
    verifiedPage: Int? = null
): TimelinePagerAnchorResolution {
    if (state.pageIndex.totalPages <= 0) return TimelinePagerAnchorResolution.Empty

    if (anchor is TimelinePagerAnchor.Materialized) {
        (state.pageIndex.loadedAssetPageIndexes[anchor.assetId] ?: verifiedPage)?.let { page ->
            return when (val captured = captureTimelinePagerAnchor(page, state, assetProvider)) {
                is TimelinePagerAnchor.Materialized -> if (captured.assetId == anchor.assetId) {
                    TimelinePagerAnchorResolution.Found(page, captured)
                } else {
                    pendingTimelinePagerResolution(page, state, anchor.assetId)
                }

                is TimelinePagerAnchor.Unresolved ->
                    pendingTimelinePagerResolution(page, state, anchor.assetId)

                null -> TimelinePagerAnchorResolution.Empty
            }
        }
    }

    val originalBucketIndex = state.buckets.indexOfFirst { it.timeBucket == anchor.timeBucket }
    if (originalBucketIndex >= 0) {
        val originalBucket = state.buckets[originalBucketIndex]
        val assets = assetProvider(originalBucket.timeBucket)
            ?: return pendingTimelinePagerResolution(
                page = state.pageIndex.bucketStartPages
                    .getOrElse(originalBucketIndex) { anchor.pageIndex }
                    .plus(anchor.localOffset)
                    .coerceIn(0, state.pageIndex.totalPages - 1),
                state = state
            )
        if (assets.isNotEmpty()) {
            // Prefer the successor that shifted into the removed asset's local
            // slot; at the end of a bucket this naturally falls back to the
            // preceding asset.
            val localOffset = anchor.localOffset.coerceAtMost(assets.lastIndex)
            val page = state.pageIndex.bucketStartPages.getOrElse(originalBucketIndex) { 0 } +
                    localOffset
            val replacement = state.projectedAsset(page, assets[localOffset])
                ?: return pendingTimelinePagerResolution(page.coerceAtMost(state.pageIndex.totalPages - 1), state)
            return TimelinePagerAnchorResolution.Found(
                pageIndex = page,
                anchor = TimelinePagerAnchor.Materialized(
                    assetId = replacement.id,
                    timeBucket = originalBucket.timeBucket,
                    localOffset = localOffset,
                    pageIndex = page
                )
            )
        }
    }

    val nearestLoaded = state.pageIndex.loadedAssetPageIndexes
        .entries
        .minWithOrNull(
            compareBy<Map.Entry<String, Int>>(
                { abs(it.value - anchor.pageIndex) },
                { if (it.value >= anchor.pageIndex) 0 else 1 },
                { it.value }
            )
        )
    if (nearestLoaded != null) {
        val replacement = captureTimelinePagerAnchor(nearestLoaded.value, state, assetProvider)
        if (replacement is TimelinePagerAnchor.Materialized) {
            return TimelinePagerAnchorResolution.Found(nearestLoaded.value, replacement)
        }
    }

    val pendingPage = anchor.pageIndex.coerceIn(0, state.pageIndex.totalPages - 1)
    return pendingTimelinePagerResolution(pendingPage, state)
}

internal fun TimelinePagerAnchor.materializedAssetId(): String? =
    (this as? TimelinePagerAnchor.Materialized)?.assetId

private data class TimelinePagerPageLocation(
    val timeBucket: String,
    val localOffset: Int
)

private fun timelinePagerPageLocation(
    page: Int,
    state: TimelineOverlayState
): TimelinePagerPageLocation? {
    val bucketIndex = state.pageIndex.pageToBucketIndex(page) ?: return null
    val bucket = state.buckets.getOrNull(bucketIndex) ?: return null
    val bucketStart = state.pageIndex.bucketStartPages.getOrNull(bucketIndex) ?: return null
    return TimelinePagerPageLocation(
        timeBucket = bucket.timeBucket,
        localOffset = page - bucketStart
    )
}

private fun pendingTimelinePagerResolution(
    page: Int,
    state: TimelineOverlayState,
    retainedAssetId: String? = null
): TimelinePagerAnchorResolution {
    val location = timelinePagerPageLocation(page, state)
        ?: return TimelinePagerAnchorResolution.Empty
    return TimelinePagerAnchorResolution.Pending(
        if (retainedAssetId != null) {
            TimelinePagerAnchor.Materialized(retainedAssetId, location.timeBucket, location.localOffset, page)
        } else {
            TimelinePagerAnchor.Unresolved(location.timeBucket, location.localOffset, page)
        }
    )
}


internal fun timelineSlideshowBucketStatus(
    loading: Boolean,
    failed: Boolean,
    cached: Boolean,
    cacheOnly: Boolean,
    sourceReady: Boolean
): com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus = when {
    loading -> com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.LOADING
    failed -> com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.FAILED
    cacheOnly && sourceReady && !cached -> com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.CACHE_UNAVAILABLE
    else -> com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.UNRESOLVED
}

internal fun timelineSlideshowSource(
    state: TimelineOverlayState,
    assetProvider: (String) -> List<Asset>?
): List<com.udnahc.immichgallery.ui.component.SlideshowSourceItem> = buildList {
    state.buckets.forEachIndexed { index, bucket ->
        val start = state.pageIndex.bucketStartPages.getOrNull(index) ?: return@forEachIndexed
        val end = state.pageIndex.bucketStartPages.getOrNull(index + 1) ?: state.pageIndex.totalPages
        val assets = assetProvider(bucket.timeBucket)
        repeat((end - start).coerceAtLeast(0)) { offset ->
            val asset = state.projectedAsset(start + offset, assets?.getOrNull(offset))
            add(com.udnahc.immichgallery.ui.component.SlideshowSourceItem(
                slot = com.udnahc.immichgallery.domain.model.SlideshowSlot.BucketOffset(bucket.timeBucket, offset),
                asset = asset,
                status = if (asset != null) com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.MATERIALIZED
                    else state.bucketStatuses[bucket.timeBucket] ?: com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus.UNRESOLVED
            ))
        }
    }
}

/** A strip item keeps the same saveable key when its lazy slot resolves. */
internal fun timelineFilmstripPageKey(page: Int, state: TimelineOverlayState): String =
    timelinePagerPageLocation(page, state)?.let { "${it.timeBucket}:${it.localOffset}" } ?: "missing:$page"
