package com.udnahc.immichgallery.data.model

import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.CropEdits
import com.udnahc.immichgallery.domain.model.CropTransform
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

@Serializable
internal data class AssetEditsRequest(val edits: List<AssetEditRequest>) {
    init {
        require(edits.isNotEmpty())
    }
}

@Serializable
internal data class AssetEditRequest(val action: String, val parameters: JsonObject)

internal fun CropEdits.toRequest(): AssetEditsRequest = AssetEditsRequest(buildList {
    crop?.let {
        add(AssetEditRequest("crop", buildJsonObject {
            put("x", it.x)
            put("y", it.y)
            put("width", it.width)
            put("height", it.height)
        }))
    }
    for (transform in transforms) {
        add(when (transform) {
            is CropTransform.Mirror -> AssetEditRequest("mirror", buildJsonObject {
                put("axis", transform.name.lowercase())
            })
            is CropTransform.Rotate -> AssetEditRequest("rotate", buildJsonObject {
                put("angle", transform.angle)
            })
        })
    }
})

internal fun EditableAssetEditsResponse.validatedEdits(assetId: String, width: Int, height: Int): CropEdits {
    require(this.assetId == assetId && assetId.isNotBlank())
    val ids = mutableSetOf<String>()
    var crop: AssetCrop? = null
    val transforms = mutableListOf<CropTransform>()
    for ((index, item) in edits.withIndex()) {
        require(item.id.isNotBlank() && ids.add(item.id))
        val parameters = item.parameters
        when (item.action) {
            "crop" -> {
                require(index == 0 && parameters.size == 4)
                crop = AssetCrop(
                    parameters.integer("x"), parameters.integer("y"),
                    parameters.integer("width"), parameters.integer("height")
                )
                require(crop.fits(width, height))
            }
            "rotate" -> {
                require(parameters.size == 1 && transforms.none { it is CropTransform.Rotate })
                transforms += CropTransform.Rotate(parameters.integer("angle"))
            }
            "mirror" -> {
                require(parameters.size == 1)
                val axis = when (parameters["axis"]) {
                    JsonPrimitive("horizontal") -> CropTransform.Mirror.HORIZONTAL
                    JsonPrimitive("vertical") -> CropTransform.Mirror.VERTICAL
                    else -> throw IllegalArgumentException("Unsupported mirror axis")
                }
                require(axis !in transforms)
                transforms += axis
            }
            else -> throw IllegalArgumentException("Unsupported edit action")
        }
    }
    return CropEdits(crop, transforms)
}

private fun JsonObject.integer(key: String): Int {
    val value = get(key) as? JsonPrimitive
    return requireNotNull(value?.takeUnless { it.isString }?.intOrNull)
}
