package com.udnahc.immichgallery.data.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Response from `GET /api/assets/{id}/edits`. Returns the sequence of edit
 * actions (crop, rotate, mirror) that Immich applies non-destructively on top
 * of the original asset when generating thumbnails / previews / downloads.
 *
 * Action parameters are polymorphic. Rather than using kotlinx.serialization's
 * polymorphism machinery (which requires a discriminator setup that Immich
 * isn't using), each parameter is optional; only the one matching the action
 * name is populated.
 */
@Immutable
@Serializable
data class AssetEditsResponse(
    val assetId: String = "",
    @Required val edits: List<AssetEditActionItem> = emptyList()
)

@Immutable
@Serializable
data class AssetEditActionItem(
    val id: String = "",
    val action: String,
    val parameters: AssetEditActionParameters = AssetEditActionParameters()
)

/**
 * Unified parameters bag — Immich's API returns different shapes per action,
 * but the fields we use for dimensions are present in only one action
 * type. Unused fields are null for irrelevant actions.
 */
@Immutable
@Serializable
data class AssetEditActionParameters(
    // Crop in oriented source coordinates, before mirror and rotation.
    val x: Int? = null,
    val y: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    // Rotate:
    val angle: Int? = null,
    val axis: String? = null
)

// The gallery dimension reader above tolerates future parameters. A whole-list
// replacement must see every key, including explicit nulls, before editing.
@Serializable
internal data class EditableAssetEditsResponse(
    val assetId: String,
    val edits: List<EditableActionResponse>
)

@Serializable
internal data class EditableActionResponse(
    val id: String,
    val action: String,
    val parameters: JsonObject
)

@Serializable
internal data class ApiKeyPermissionsResponse(val permissions: List<String>)
