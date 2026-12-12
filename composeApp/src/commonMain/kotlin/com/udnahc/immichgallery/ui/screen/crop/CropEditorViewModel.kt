package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.udnahc.immichgallery.domain.model.CropPermissions
import com.udnahc.immichgallery.domain.model.CropSaveResult
import com.udnahc.immichgallery.domain.model.CropUnavailable
import com.udnahc.immichgallery.domain.model.CropUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

// Owned by the editor composition, including its load/save coroutines. A
// nested stack and its covered viewer must never share a draft or a target.
internal class CropEditorViewModel(
    private val id: String,
    private val permissions: CropPermissions,
    private val tools: CropTools
) {
    var state by mutableStateOf(CropEditorState())
        private set

    suspend fun load() {
        state = CropEditorState()
        val result = withContext(Dispatchers.IO) { tools.load(id, permissions) }
        val data = result.getOrNull()
        state = when {
            data == null -> CropEditorState(unavailable =
                (result.exceptionOrNull() as? CropUnavailableException)?.reason ?: CropUnavailable.LOAD_FAILED)
            data.assetId != id || data.permissions != permissions ->
                CropEditorState(unavailable = CropUnavailable.SOURCE_CHANGED)
            else -> CropEditorState(draft = CropDraft(data))
        }
    }

    private val locked: Boolean
        get() = state.saving || state.confirmDiscard || state.result is CropSaveResult.Accepted ||
            state.result == CropSaveResult.AcceptedCacheFailed

    fun update(draft: CropDraft) {
        if (!locked && state.draft?.editor == draft.editor) {
            state = state.copy(draft = draft, result = null)
        }
    }

    fun dismiss(close: () -> Unit) {
        if (state.saving) return
        if (state.draft?.dirty == true) state = state.copy(confirmDiscard = true) else close()
    }

    fun keepEditing() {
        state = state.copy(confirmDiscard = false)
    }

    suspend fun save() {
        val draft = state.draft ?: return
        if (!draft.canSave || locked) return
        state = state.copy(saving = true, result = null)
        val result = withContext(Dispatchers.IO) { tools.save(draft.editor, draft.change) }
        state = state.copy(saving = false, result = result)
    }
}
