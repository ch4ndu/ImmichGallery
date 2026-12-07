package com.udnahc.immichgallery.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RowPackingTest {
    @Test
    fun defaultTargetRowHeightUsesThreeColumnsWhenWidthIsMeasured() {
        assertEquals(120f, defaultTargetRowHeightForWidth(360f))
    }

    @Test
    fun unmeasuredViewportBoundsDoNotClampSavedRowHeight() {
        val savedHeight = 220f
        val bounds = rowHeightBoundsForViewport(0f)

        assertEquals(savedHeight, bounds.clamp(savedHeight))
    }

    @Test
    fun wideImageAtRowStartPromotesWhenUnderTargetAndViewportCaps() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 2f)),
            availableWidth = 300f,
            targetRowHeight = 120f,
            spacing = 2f,
            maxRowHeight = 220f
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("wide"), rows.single().assetIds())
        assertEquals(150f, rows.single().rowHeight)
    }

    @Test
    fun wideImageAtRowStartDoesNotPromoteWhenAboveTargetMultiplier() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 2f), asset("regular", aspectRatio = 1f)),
            availableWidth = 300f,
            targetRowHeight = 80f,
            spacing = 2f,
            maxRowHeight = 220f
        )

        assertEquals(1, rows.size)
        assertEquals(listOf("wide", "regular"), rows.single().assetIds())
        assertFalse(rows.single().isComplete)
        assertEquals(80f, rows.single().rowHeight)
    }

    @Test
    fun wideImageAfterPendingPhotosPacksNormally() {
        val rows = packIntoRows(
            assets = listOf(asset("regular", aspectRatio = 1f), asset("wide", aspectRatio = 2f)),
            availableWidth = 300f,
            targetRowHeight = 120f,
            spacing = 2f,
            maxRowHeight = 220f
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("regular", "wide"), rows.single().assetIds())
        assertEquals((300f - 2f) / 3f, rows.single().rowHeight)
    }

    @Test
    fun wideImageExceedingViewportMaxPacksNormally() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 2f), asset("regular", aspectRatio = 1f)),
            availableWidth = 300f,
            targetRowHeight = 120f,
            spacing = 2f,
            maxRowHeight = 100f
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("wide", "regular"), rows.single().assetIds())
        assertEquals((300f - 2f) / 3f, rows.single().rowHeight)
    }

    @Test
    fun wideImagePromotionCanBeDisabledForMosaicFallbackRows() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 2f), asset("regular", aspectRatio = 1f)),
            availableWidth = 300f,
            targetRowHeight = 120f,
            spacing = 2f,
            maxRowHeight = 220f,
            promoteWideImages = false
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("wide", "regular"), rows.single().assetIds())
        assertEquals((300f - 2f) / 3f, rows.single().rowHeight)
    }

    @Test
    fun omittedMinimumCompletePhotosStillAllowsSinglePhotoJustifiedRow() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 4f)),
            availableWidth = 300f,
            targetRowHeight = 100f,
            spacing = 0f,
            maxRowHeight = 220f,
            promoteWideImages = false
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("wide"), rows.single().assetIds())
        assertEquals(75f, rows.single().rowHeight)
    }

    @Test
    fun minimumCompletePhotosRequiresSecondPhotoBeforeCompletingWideRow() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 4f), asset("regular", aspectRatio = 1f)),
            availableWidth = 300f,
            targetRowHeight = 100f,
            spacing = 0f,
            maxRowHeight = 220f,
            promoteWideImages = false,
            minCompleteRowPhotos = 2
        )

        assertEquals(1, rows.size)
        assertTrue(rows.single().isComplete)
        assertEquals(listOf("wide", "regular"), rows.single().assetIds())
        assertEquals(60f, rows.single().rowHeight)
    }

    @Test
    fun minimumCompletePhotosAllowsFinalSinglePhotoIncompleteRow() {
        val rows = packIntoRows(
            assets = listOf(asset("wide", aspectRatio = 4f)),
            availableWidth = 300f,
            targetRowHeight = 100f,
            spacing = 0f,
            maxRowHeight = 220f,
            promoteWideImages = false,
            minCompleteRowPhotos = 2
        )

        assertEquals(1, rows.size)
        assertFalse(rows.single().isComplete)
        assertEquals(listOf("wide"), rows.single().assetIds())
        assertEquals(100f, rows.single().rowHeight)
    }

    @Test
    fun regularFinalIncompleteRowBehaviorRemainsUnchanged() {
        val rows = packIntoRows(
            assets = listOf(asset("a", aspectRatio = 1f), asset("b", aspectRatio = 1f)),
            availableWidth = 300f,
            targetRowHeight = 100f,
            spacing = 2f,
            maxRowHeight = 220f
        )

        assertEquals(1, rows.size)
        assertFalse(rows.single().isComplete)
        assertEquals(listOf("a", "b"), rows.single().assetIds())
        assertEquals(100f, rows.single().rowHeight)
    }

    @Test
    fun nonFiniteLayoutDimensionsProduceNoRows() {
        val assets = listOf(asset("a", 1f))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            fun pack(width: Float = 200f, target: Float = 100f, gap: Float = 2f, max: Float = 300f, min: Float = 0f) =
                packIntoRows(assets, availableWidth = width, targetRowHeight = target, spacing = gap,
                    maxRowHeight = max, minCompleteRowHeight = min)
            assertTrue(pack(width = bad).isEmpty())
            assertTrue(pack(target = bad).isEmpty())
            assertTrue(pack(gap = bad).isEmpty())
            assertTrue(pack(max = bad).isEmpty())
            assertTrue(pack(min = bad).isEmpty())
        }
    }

    @Test
    fun invalidAspectsPackAndRenderAsSquares() {
        val assets = listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f).mapIndexed { i, ratio -> asset("$i", ratio) }
        val rows = packIntoRows(assets, availableWidth = 200f, targetRowHeight = 100f, spacing = 0f)
        assertEquals(listOf(100f, 100f), rows.map { it.rowHeight })
        assertEquals(List(4) { 1f }, rows.flatMap { it.photos }.map { it.asset.aspectRatio })
    }

    @Test
    fun wideGapsSplitBeforeACompletedOrMinimumCountRowLosesItsPhotoWidth() {
        val assets = List(5) { asset("$it", 1f) }
        for (gap in listOf(50f, 100f, 125f)) {
            val rows = packIntoRows(assets, availableWidth = 100f, targetRowHeight = 5f,
                spacing = gap, minCompleteRowPhotos = 3)
            assertEquals(assets.map { it.id }, rows.flatMap { it.assetIds() })
            assertTrue(rows.all { it.rowHeight.isFinite() && it.rowHeight > 0f && (it.photos.size - 1) * gap < 100f })
        }
    }

    private fun asset(id: String, aspectRatio: Float): Asset =
        Asset(
            id = id,
            type = AssetType.IMAGE,
            fileName = "$id.jpg",
            createdAt = "2026-05-02T00:00:00Z",
            thumbnailUrl = "",
            originalUrl = "",
            aspectRatio = aspectRatio
        )

    private fun RowItem.assetIds(): List<String> = photos.map { it.asset.id }
}
