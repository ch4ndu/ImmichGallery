package com.udnahc.immichgallery.domain.model

import com.udnahc.immichgallery.data.model.EditableAssetEditsResponse
import com.udnahc.immichgallery.data.model.toRequest
import com.udnahc.immichgallery.data.model.validatedEdits
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssetCropTest {
    @Test
    fun permissionsRequireEveryGrantButDoNotRequireDownloadOrDelete() {
        val grants = setOf("asset.view", "asset.read", "asset.edit.get", "asset.edit.create")
        assertTrue(grants.allowsCrop())
        assertTrue(setOf("all").allowsCrop())
        for (missing in grants) assertFalse((grants - missing).allowsCrop())
    }

    @Test
    fun strictReplacementRejectsAmbiguousOrLossyLists() {
        val rotate = """{"id":"r","action":"rotate","parameters":{"angle":90}}"""
        val mirror = """{"id":"m","action":"mirror","parameters":{"axis":"vertical"}}"""
        val crop = """{"id":"c","action":"crop","parameters":{"x":60,"y":5,"width":40,"height":80}}"""
        fun decode(list: String) = Json.decodeFromString<EditableAssetEditsResponse>(
            """{"assetId":"a","edits":[$list]}"""
        ).validatedEdits("a", 100, 200)

        assertEquals(2f, decode("$crop,$mirror,$rotate").aspect(100, 200))
        for (invalid in listOf(
            "$rotate,$crop", "$crop,$crop", "$mirror,${mirror.replace("\"m\"", "\"b\"")}",
            "$rotate,${rotate.replace("\"r\"", "\"s\"")}", mirror.replace("vertical", "diagonal"),
            mirror.replace("axis", "unknown"), rotate.replace("rotate", "blur"),
            rotate.replace("90", "-90"), rotate.replace("90", "\"90\""),
            rotate.replace("90", "90,\"axis\":null"), crop.replace("\"y\":5,", ""),
            crop.replace("60", "61"), crop.replace("40", "2147483647")
        )) {
            assertFailsWith<IllegalArgumentException>(invalid) { decode(invalid) }
        }
        assertFailsWith<IllegalArgumentException> { decode("").toRequest() }
    }
}
