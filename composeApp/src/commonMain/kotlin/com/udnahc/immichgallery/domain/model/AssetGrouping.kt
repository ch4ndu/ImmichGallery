package com.udnahc.immichgallery.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.parseOrNull
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Immutable
data class AssetGroup(
    val label: String,
    val assets: List<Asset>,
    val displayLabel: AssetGroupDisplayLabel? = null
)

@Immutable
sealed interface AssetGroupDisplayLabel {
    data class Month(val year: Int, val monthNumber: Int) : AssetGroupDisplayLabel
    data class Day(val date: LocalDate) : AssetGroupDisplayLabel
    data object UnknownDate : AssetGroupDisplayLabel
}

enum class GroupSize { NONE, MONTH, DAY }

fun groupAssets(
    assets: List<Asset>,
    groupSize: GroupSize
): List<AssetGroup> = groupAssets(assets, groupSize, preserveSourceOrder = false)

internal fun groupAssets(
    assets: List<Asset>,
    groupSize: GroupSize,
    preserveSourceOrder: Boolean
): List<AssetGroup> {
    if (assets.isEmpty()) return emptyList()
    if (groupSize == GroupSize.NONE) return listOf(AssetGroup("", assets))
    val tz = TimeZone.currentSystemDefault()
    val grouped = assets.asSequence().map { it to Instant.parseOrNull(it.createdAt) }
        .groupBy { (asset, instant) ->
            val localDate = try {
                instant?.toLocalDateTime(tz)?.date
            } catch (_: DateTimeArithmeticException) {
                null
            }
            val date = localDate ?: LocalDate.parseOrNull(asset.createdAt.take(10))
            if (date != null && groupSize == GroupSize.MONTH) LocalDate(date.year, date.month, 1) else date
        }
    // Album refs already have the server's order. Keep the first occurrence of
    // each date and the original asset order within it, with unknown dates last.
    val groups = if (preserveSourceOrder) grouped.entries else grouped.entries.sortedByDescending { it.key }
    val datedGroups = groups.mapNotNull { (date, entries) ->
        if (date == null) return@mapNotNull null
        val ordered = if (preserveSourceOrder) entries else {
            entries.sortedWith(compareByDescending<Pair<Asset, Instant?>> { it.second }
                .thenByDescending { it.first.createdAt })
        }
        val groupAssets = ordered.map { it.first }
        if (groupSize == GroupSize.MONTH) {
            val monthNumber = date.month.ordinal + 1
            AssetGroup(
                "month:${date.year}-${monthNumber.toString().padStart(2, '0')}", groupAssets,
                AssetGroupDisplayLabel.Month(date.year, monthNumber)
            )
        } else {
            AssetGroup("day:$date", groupAssets, AssetGroupDisplayLabel.Day(date))
        }
    }
    val unknown = grouped[null]?.let { entries ->
        AssetGroup(UNKNOWN_DATE_GROUP_KEY, entries.map { it.first }, AssetGroupDisplayLabel.UnknownDate)
    }
    return datedGroups + listOfNotNull(unknown)
}

private const val UNKNOWN_DATE_GROUP_KEY = "unknown-date"
