package com.udnahc.immichgallery.domain.model

import androidx.compose.runtime.Immutable

const val DEFAULT_TARGET_ROW_HEIGHT = 150f
const val MIN_TARGET_ROW_HEIGHT_FRACTION = 0.10f
const val MAX_TARGET_ROW_HEIGHT_FRACTION = 0.35f
const val GRID_SPACING_DP = 2f
const val WIDE_FULL_WIDTH_ASPECT_RATIO = 1.5f
const val WIDE_FULL_WIDTH_TARGET_MULTIPLIER = 1.5f

@Immutable
data class RowHeightBounds(
    val min: Float,
    val max: Float
) {
    fun clamp(height: Float): Float = height.coerceIn(min, max)
}

fun rowHeightBoundsForViewport(viewportHeightDp: Float): RowHeightBounds {
    if (!viewportHeightDp.isFinite() || viewportHeightDp <= 0f) {
        return RowHeightBounds(0f, Float.MAX_VALUE)
    }
    return RowHeightBounds(
        min = viewportHeightDp * MIN_TARGET_ROW_HEIGHT_FRACTION,
        max = viewportHeightDp * MAX_TARGET_ROW_HEIGHT_FRACTION
    )
}

fun packIntoRows(
    assets: List<Asset>,
    bucketIndex: Int = 0,
    sectionLabel: String = "",
    availableWidth: Float,
    targetRowHeight: Float,
    spacing: Float,
    maxRowHeight: Float = Float.MAX_VALUE,
    promoteWideImages: Boolean = true,
    minCompleteRowPhotos: Int = 1,
    kind: RowItemKind = RowItemKind.STANDARD,
    sourceStartIndexOffset: Int = 0,
    minCompleteRowHeight: Float = 0f,
    rowKeyPrefix: String = "row"
): List<RowItem> {
    if (assets.isEmpty() || !availableWidth.isFinite() || availableWidth <= 0f ||
        !targetRowHeight.isFinite() || targetRowHeight <= 0f || !maxRowHeight.isFinite() || maxRowHeight <= 0f ||
        !spacing.isFinite() || spacing < 0f || !minCompleteRowHeight.isFinite() || minCompleteRowHeight < 0f
    ) return emptyList()
    val rows = mutableListOf<RowItem>()
    var currentRow = mutableListOf<PhotoItem>()
    var currentSumAR = 0.0
    var currentRowSourceStartIndex = sourceStartIndexOffset

    fun rowKey(
        sourceStartIndex: Int,
        firstPhoto: PhotoItem
    ): String =
        if (rowKeyPrefix == "mosaic_fallback_row") {
            fallbackRowGridKey(bucketIndex, sectionLabel, sourceStartIndex)
        } else {
            "${rowKeyPrefix}_${firstPhoto.gridKey}"
        }

    fun clampedRowHeight(height: Float): Float =
        if (minCompleteRowHeight > 0f) {
            maxOf(height, minCompleteRowHeight).coerceAtMost(maxRowHeight)
        } else {
            height
        }

    for ((assetIndex, asset) in assets.withIndex()) {
        val sourceIndex = sourceStartIndexOffset + assetIndex
        val ratio = asset.aspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        val photoItem = PhotoItem(
            gridKey = "p_${asset.id}",
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            asset = if (ratio == asset.aspectRatio) asset else asset.copy(aspectRatio = ratio)
        )
        if (promoteWideImages &&
            currentRow.isEmpty() &&
            ratio >= WIDE_FULL_WIDTH_ASPECT_RATIO
        ) {
            val fullWidthHeight = (availableWidth / ratio).coerceAtLeast(Float.MIN_VALUE)
            val maxPromotedHeight = minOf(
                maxRowHeight,
                targetRowHeight * WIDE_FULL_WIDTH_TARGET_MULTIPLIER
            )
            if (fullWidthHeight <= maxPromotedHeight) {
                rows.add(
                    RowItem(
                        gridKey = rowKey(sourceIndex, photoItem),
                        bucketIndex = bucketIndex,
                        sectionLabel = sectionLabel,
                        photos = listOf(photoItem),
                        rowHeight = clampedRowHeight(fullWidthHeight),
                        kind = kind,
                        sourceStartIndex = sourceIndex,
                        sourceCount = 1
                    )
                )
                continue
            }
        }
        if (currentRow.isEmpty()) {
            currentRowSourceStartIndex = sourceIndex
        }
        currentRow.add(photoItem)
        currentSumAR += ratio
        val gapWidth = (currentRow.size - 1) * spacing.toDouble()
        val neededWidth = targetRowHeight * currentSumAR + gapWidth
        val rowIsFull = neededWidth >= availableWidth && currentRow.size >= minCompleteRowPhotos
        // Finish this row before adding a gap that would leave no width for photos.
        val nextGapWouldFillRow = assetIndex < assets.lastIndex && gapWidth + spacing >= availableWidth
        if (rowIsFull || nextGapWouldFillRow) {
            val fittedHeight = ((availableWidth - gapWidth) / currentSumAR).toFloat()
                .coerceIn(Float.MIN_VALUE, Float.MAX_VALUE)
            val actualHeight = if (rowIsFull) fittedHeight else minOf(targetRowHeight, fittedHeight)
            rows.add(
                RowItem(
                    gridKey = rowKey(currentRowSourceStartIndex, currentRow.first()),
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    photos = currentRow.toList(),
                    rowHeight = clampedRowHeight(actualHeight),
                    isComplete = rowIsFull,
                    kind = kind,
                    sourceStartIndex = currentRowSourceStartIndex,
                    sourceCount = currentRow.size
                )
            )
            currentRow = mutableListOf()
            currentSumAR = 0.0
            currentRowSourceStartIndex = sourceIndex + 1
        }
    }
    if (currentRow.isNotEmpty()) {
        rows.add(
            RowItem(
                gridKey = rowKey(currentRowSourceStartIndex, currentRow.first()),
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                photos = currentRow.toList(),
                rowHeight = clampedRowHeight(targetRowHeight),
                isComplete = false,
                kind = kind,
                sourceStartIndex = currentRowSourceStartIndex,
                sourceCount = currentRow.size
            )
        )
    }
    return rows
}
