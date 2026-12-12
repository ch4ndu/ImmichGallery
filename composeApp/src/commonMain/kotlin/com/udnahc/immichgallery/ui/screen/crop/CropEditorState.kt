package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.runtime.compositionLocalOf
import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.CropChange
import com.udnahc.immichgallery.domain.model.CropEditorData
import com.udnahc.immichgallery.domain.model.CropPermissions
import com.udnahc.immichgallery.domain.model.CropSaveResult
import com.udnahc.immichgallery.domain.model.CropUnavailable

internal class CropTools(
    val permissions: CropPermissions?,
    val load: suspend (String, CropPermissions) -> Result<CropEditorData>,
    val save: suspend (CropEditorData, CropChange) -> CropSaveResult,
    val refresh: suspend (AssetEditRevision, suspend (String) -> Boolean) -> Boolean,
    val ownerEpoch: Long? = permissions?.session?.ownerEpoch,
    val permissionsPending: Boolean = false
)

internal val LocalCropTools = compositionLocalOf<CropTools?> { null }

internal enum class CropPreset(val ratio: Float?) {
    FREE(null), ORIGINAL(null), SQUARE(1f), FOUR_THREE(4f / 3), THREE_FOUR(3f / 4),
    THREE_TWO(1.5f), TWO_THREE(2f / 3), SIXTEEN_NINE(16f / 9), NINE_SIXTEEN(9f / 16);

    fun ratio(geometry: CropGeometry) = if (this == ORIGINAL) geometry.originalRatio else ratio
}

internal data class CropDraft(
    val editor: CropEditorData,
    val selection: AssetCrop = editor.initialSelection,
    val preset: CropPreset = CropPreset.FREE,
    val removing: Boolean = false
) {
    val change get() = if (removing) CropChange.Remove else CropChange.Select(selection)
    val dirty get() = removing || selection != editor.initialSelection
    val canSave get() = editor.replacement(change) != null

    fun select(crop: AssetCrop) = copy(selection = crop, removing = false)
    fun remove() = if (editor.canRemove) CropDraft(editor, editor.fullFrame, removing = true) else this
}

internal data class CropEditorState(
    val draft: CropDraft? = null,
    val unavailable: CropUnavailable? = null,
    val saving: Boolean = false,
    val confirmDiscard: Boolean = false,
    val result: CropSaveResult? = null
)
