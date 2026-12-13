package com.udnahc.immichgallery.domain.model

import com.udnahc.immichgallery.data.repository.SessionOperationStamp

internal data class CropPermissions(
    val session: SessionOperationStamp,
    val ownerId: String,
    val canDelete: Boolean
)

internal fun Set<String>.allowsCrop(): Boolean =
    "all" in this || containsAll(listOf("asset.read", "asset.view", "asset.edit.get", "asset.edit.create"))

internal data class AssetCrop(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun fits(sourceWidth: Int, sourceHeight: Int): Boolean =
        x >= 0 && y >= 0 && width > 0 && height > 0 &&
            x <= sourceWidth - width && y <= sourceHeight - height
}

internal sealed interface CropTransform {
    enum class Mirror : CropTransform { HORIZONTAL, VERTICAL }
    data class Rotate(val angle: Int) : CropTransform {
        init {
            require(angle in 0..270 && angle % 90 == 0)
        }
    }
}

internal data class CropEdits(val crop: AssetCrop?, val transforms: List<CropTransform>) {
    val isEdited: Boolean get() = crop != null || transforms.isNotEmpty()

    fun aspect(sourceWidth: Int, sourceHeight: Int): Float {
        val width = crop?.width ?: sourceWidth
        val height = crop?.height ?: sourceHeight
        val swap = transforms.any { it is CropTransform.Rotate && it.angle % 180 != 0 }
        return if (swap) height.toFloat() / width else width.toFloat() / height
    }
}

internal data class CropEditorData(
    val permissions: CropPermissions,
    val assetId: String,
    val previewUrl: String,
    val width: Int,
    val height: Int,
    val orientation: String?,
    val fileName: String,
    val mimeType: String,
    val checksum: String,
    val edits: CropEdits,
    val editIds: List<String>,
    val revision: String?,
    val thumbhash: String? = null
) {
    val fullFrame get() = AssetCrop(0, 0, width, height)
    val initialSelection get() = edits.crop ?: fullFrame
    val canRemove get() = edits.crop != null && (edits.transforms.isNotEmpty() || permissions.canDelete)

    // A full-frame drag is never an implicit deletion, even with delete permission.
    fun replacement(change: CropChange): CropEdits? = when (change) {
        CropChange.Remove -> if (canRemove) edits.copy(crop = null) else null
        is CropChange.Select -> change.crop
            .takeIf { it.fits(width, height) && it != fullFrame && it != edits.crop }
            ?.let { edits.copy(crop = it) }
    }
}

internal sealed interface CropChange {
    data class Select(val crop: AssetCrop) : CropChange
    data object Remove : CropChange
}

internal enum class CropUnavailable {
    ACCESS, WRONG_OWNER, UNSUPPORTED_MEDIA, MISSING_DIMENSIONS, UNSUPPORTED_EDITS, SOURCE_CHANGED, LOAD_FAILED
}

internal class CropUnavailableException(val reason: CropUnavailable) : Exception()

internal data class AssetEditRevision(
    val assetId: String,
    val revision: String,
    val needsRefresh: Boolean,
    val session: SessionOperationStamp
)

internal data class SavedCropGeometry(
    val aspectRatio: Float,
    val isEdited: Boolean,
    val changedTimelineBuckets: List<String>
)

internal data class AssetEditState(
    val image: AssetEditRevision,
    val geometry: SavedCropGeometry?,
    val previousThumbhash: String? = null
)

internal sealed interface CropSaveResult {
    data class Accepted(val state: AssetEditState) : CropSaveResult
    data object Invalid : CropSaveResult
    data object Busy : CropSaveResult
    data object Conflict : CropSaveResult
    data object Failed : CropSaveResult
    data object UnknownOutcome : CropSaveResult
    data object AcceptedCacheFailed : CropSaveResult
}

internal fun Asset.withEditGeometry(edit: AssetEditState?): Asset {
    val geometry = edit?.takeIf { it.image.assetId == id }?.geometry ?: return this
    if (aspectRatio == geometry.aspectRatio && isEdited == geometry.isEdited) return this
    return copy(aspectRatio = geometry.aspectRatio, isEdited = geometry.isEdited)
}

internal fun List<Asset>.withEditGeometry(edits: Map<String, AssetEditState>): List<Asset> {
    if (edits.isEmpty() || none { it.withEditGeometry(edits[it.id]) !== it }) return this
    return map { it.withEditGeometry(edits[it.id]) }
}
