package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.udnahc.immichgallery.ui.component.LocalThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.StackSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class CropViewer(
    val originId: String? = null,
    val selectionEpoch: Int = 0,
    val ownerKey: String? = null,
    val stack: StackSession.Ready? = null
)

internal val LocalCropViewer = compositionLocalOf { CropViewer() }

// One editor per navigation entry. Only a live UI supplies actions and consumes
// results. Neither the draft nor the stack snapshot enters saved state.
internal class CropEditorSession : ViewModel() {
    var editor by mutableStateOf<CropEditorViewModel?>(null)
        private set
    var savingPreview by mutableStateOf<CropPreview?>(null)
        private set
    private var operation: Job? = null

    fun open(viewer: CropViewer, id: String, tools: CropTools) {
        val permissions = tools.permissions ?: return
        if (editor != null || permissions.session.ownerEpoch != tools.ownerEpoch) return
        val model = CropEditorViewModel(id, permissions, viewer)
        editor = model
        operation = viewModelScope.launch { model.load(tools) }
    }

    fun retry(model: CropEditorViewModel, tools: CropTools) {
        if (editor !== model || operation?.isActive == true || model.state.unavailable == null) return
        operation = viewModelScope.launch { model.load(tools) }
    }

    fun save(model: CropEditorViewModel, tools: CropTools, preview: CropPreview) {
        if (editor !== model || operation?.isActive == true) return
        savingPreview = preview
        operation = viewModelScope.launch { model.save(tools) }
    }

    fun close(model: CropEditorViewModel) {
        if (editor !== model) return
        editor = null
        savingPreview = null
        operation?.cancel()
        operation = null
    }

    override fun onCleared() {
        editor?.let(::close)
    }
}

@Composable
internal fun cropEditorSession(): CropEditorSession? {
    val owner = LocalViewModelStoreOwner.current ?: return null
    val session = viewModel<CropEditorSession>(viewModelStoreOwner = owner) { CropEditorSession() }
    val tools = LocalCropTools.current
    val ownerEpoch = LocalThumbnailEnvironment.current?.ownerEpoch
    val model = session.editor
    if (model != null) {
        val expected = model.permissions.session.ownerEpoch
        if (tools == null || tools.ownerEpoch != expected || (ownerEpoch != null && ownerEpoch != expected) ||
            (!tools.permissionsPending && tools.permissions != model.permissions)
        ) {
            SideEffect { session.close(model) }
            return null
        }
    }
    return session
}
