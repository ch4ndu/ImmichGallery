package com.udnahc.immichgallery.domain.usecase.timeline

import com.udnahc.immichgallery.data.repository.TimelineRepository
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelinePageIndex

class GetBucketAssetsUseCase(
    private val repository: TimelineRepository
) {
    suspend operator fun invoke(timeBucket: String): List<Asset> =
        repository.getAssetsForBucket(timeBucket)

    internal suspend fun verifiedSnapshot(timeBucket: String, expectedFingerprint: String? = null) =
        repository.getVerifiedBucketSnapshot(timeBucket, expectedFingerprint)

    internal suspend fun verifiedBuckets() = repository.getVerifiedBuckets()

    internal suspend fun verifiedPage(
        assetId: String,
        buckets: List<TimelineBucket>,
        pages: TimelinePageIndex
    ): Int? {
        val location = repository.getVerifiedAssetLocation(assetId) ?: return null
        val index = buckets.indexOfFirst { it.timeBucket == location.timeBucket }
        // A transfer may have overtaken the displayed page starts. Only a missing ID means absent.
        check(
            location.assetCount == pages.bucketPageCounts.getOrNull(index) &&
                    location.localOffset in 0 until location.assetCount
        ) { "Timeline page counts changed" }
        return pages.bucketStartPages[index] + location.localOffset
    }
}
