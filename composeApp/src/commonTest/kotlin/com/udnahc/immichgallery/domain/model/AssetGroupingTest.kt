package com.udnahc.immichgallery.domain.model

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AssetGroupingTest {
    @Test
    fun monthGroupingPreservesMalformedDatesInUnknownGroup() {
        val valid = asset("valid", "2026-05-10T12:00:00Z")
        val missing = asset("missing", "")
        val malformed = asset("malformed", "not-a-date")

        val groups = groupAssets(listOf(missing, valid, malformed), GroupSize.MONTH)

        assertEquals(listOf("valid"), groups[0].assets.map(Asset::id))
        assertEquals(AssetGroupDisplayLabel.Month(2026, 5), groups[0].displayLabel)
        assertEquals(setOf("missing", "malformed"), groups[1].assets.mapTo(mutableSetOf(), Asset::id))
        assertIs<AssetGroupDisplayLabel.UnknownDate>(groups[1].displayLabel)
    }

    @Test
    fun dayGroupingPreservesMalformedDatesInUnknownGroup() {
        val valid = asset("valid", "2026-05-10")
        val missing = asset("missing", "")

        val groups = groupAssets(listOf(missing, valid), GroupSize.DAY)

        assertEquals(AssetGroupDisplayLabel.Day(LocalDate(2026, 5, 10)), groups[0].displayLabel)
        assertEquals(listOf("valid"), groups[0].assets.map(Asset::id))
        assertEquals(listOf("missing"), groups[1].assets.map(Asset::id))
        assertIs<AssetGroupDisplayLabel.UnknownDate>(groups[1].displayLabel)
    }

    @Test
    fun dayAndMonthSortByInstantThenRawTimestampAndKeepUnknownSourceOrder() {
        val assets = listOf(
            asset("unknown-first", ""), asset("older", "2026-05-10T14:34:09+02:00"),
            asset("equal-z", "2026-05-10T12:34:10Z"), asset("unknown-last", "zzz"),
            asset("equal-offset", "2026-05-10T14:34:10+02:00")
        )
        for (size in listOf(GroupSize.DAY, GroupSize.MONTH)) {
            val groups = groupAssets(assets, size)
            assertEquals(listOf("equal-offset", "equal-z", "older"), groups.first().assets.map(Asset::id))
            assertEquals(listOf("unknown-first", "unknown-last"), groups.last().assets.map(Asset::id))
        }
    }

    @Test
    fun albumGroupingKeepsSourceDirectionAndTiesWithUnknownDatesLast() {
        val early = asset("early", "2026-05-10")
        val tie = asset("tie", early.createdAt)
        val late = asset("late", "2026-06-10")
        val unknown = asset("unknown", "bad-date")

        for (size in listOf(GroupSize.DAY, GroupSize.MONTH)) {
            val ascending = groupAssets(listOf(tie, unknown, early, late), size, preserveSourceOrder = true)
            val descending = groupAssets(listOf(late, unknown, tie, early), size, preserveSourceOrder = true)

            assertEquals(listOf(listOf(tie, early), listOf(late), listOf(unknown)), ascending.map { it.assets })
            assertEquals(listOf(listOf(late), listOf(tie, early), listOf(unknown)), descending.map { it.assets })
            assertIs<AssetGroupDisplayLabel.UnknownDate>(ascending.last().displayLabel)
        }
    }

    @Test
    fun noGroupingPreservesOriginalOrderWithoutHeader() {
        val assets = listOf(asset("first", ""), asset("second", "2026-05-10"))

        val group = groupAssets(assets, GroupSize.NONE).single()

        assertEquals("", group.label)
        assertEquals(null, group.displayLabel)
        assertEquals(assets, group.assets)
    }

    private fun asset(id: String, createdAt: String): Asset = Asset(
        id = id,
        type = AssetType.IMAGE,
        fileName = "$id.jpg",
        createdAt = createdAt,
        thumbnailUrl = "https://example.test/$id/thumb",
        originalUrl = "https://example.test/$id/original"
    )
}
