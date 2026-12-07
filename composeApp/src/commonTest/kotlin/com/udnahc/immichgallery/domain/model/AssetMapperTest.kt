package com.udnahc.immichgallery.domain.model

import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.ExifInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AssetMapperTest {
    @Test
    fun invalidDimensionsAndRatiosFallThroughToValidSources() {
        val exif = ExifInfo(exifImageWidth = 3, exifImageHeight = 2)
        for (width in listOf(0, -1)) {
            for (ratio in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -2f)) {
                val response = AssetResponse("a", width = width, height = 2, ratio = ratio, exifInfo = exif)
                assertEquals(1.5f, response.toDomain("").aspectRatio)
                assertEquals(1f, response.copy(exifInfo = exif.copy(exifImageWidth = width)).toAssetEntity().aspectRatio)
            }
        }
        assertEquals(2f, AssetResponse("a", width = 1, height = -1, ratio = 2f).toDomain("").aspectRatio)
    }

    @Test
    fun exifFallbackOrientsOnceAndValidTopLevelPairRemainsPreferred() {
        for (orientation in listOf("5", "6", "7", "8", " 90 ", "-90", "1", null)) {
            val exif = ExifInfo(exifImageWidth = 400, exifImageHeight = 200, orientation = orientation)
            val response = AssetResponse("a", exifInfo = exif)
            assertEquals(if (orientation == "1" || orientation == null) 2f else 0.5f, response.toAssetEntity().aspectRatio)
            assertEquals(3f, response.copy(width = 300, height = 100).toDomain("").aspectRatio)
        }
    }

    @Test
    fun bothRoomMappingsReplaceUnusablePersistedAspects() {
        val asset = AssetResponse("a", ratio = 2f).toAssetEntity()
        for (ratio in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -2f, 2f)) {
            val row = asset.copy(aspectRatio = ratio)
            val expected = if (ratio == 2f) 2f else 1f
            assertEquals(expected, row.toDomain("").aspectRatio)
            assertEquals(expected, row.toDomainOrNull("")?.aspectRatio)
        }
    }

    @Test
    fun detailDimensionsPreferExifOverTopLevelValues() {
        val detail = AssetResponse(
            id = "asset-1",
            width = 4000,
            height = 3000,
            exifInfo = ExifInfo(exifImageWidth = 1200, exifImageHeight = 800)
        ).toDetail("https://example.test")

        assertEquals(1200, detail.width)
        assertEquals(800, detail.height)
    }

    @Test
    fun detailDimensionsFallBackIndependentlyToTopLevelValues() {
        val detail = AssetResponse(
            id = "asset-1",
            width = 4000,
            height = 3000,
            exifInfo = ExifInfo(exifImageWidth = 1200, exifImageHeight = null)
        ).toDetail("https://example.test")

        assertEquals(1200, detail.width)
        assertEquals(3000, detail.height)
    }

    @Test
    fun videoDetailDimensionsFallBackIndependentlyToTopLevelWidth() {
        val detail = AssetResponse(
            id = "asset-1",
            type = "VIDEO",
            width = 4000,
            height = 3000,
            exifInfo = ExifInfo(exifImageWidth = null, exifImageHeight = 800)
        ).toDetail("https://example.test")

        assertEquals(4000, detail.width)
        assertEquals(800, detail.height)
    }

    @Test
    fun detailDimensionsRemainAbsentWhenExifAndTopLevelValuesAreAbsent() {
        val detail = AssetResponse(id = "asset-1").toDetail("https://example.test")

        assertNull(detail.width)
        assertNull(detail.height)
    }
}
