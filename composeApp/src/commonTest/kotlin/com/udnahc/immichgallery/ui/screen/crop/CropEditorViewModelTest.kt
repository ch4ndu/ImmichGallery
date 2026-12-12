package com.udnahc.immichgallery.ui.screen.crop

import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CropEditorViewModelTest {
    private val permissions = CropPermissions(SessionOperationStamp(1, 2), "owner", canDelete = false)
    private val editor = CropEditorData(
        permissions, "a", "preview", 400, 200, null, "a.jpg", "image/jpeg", "sum",
        CropEdits(AssetCrop(20, 30, 100, 80), emptyList()), listOf("edit"), null
    )

    @Test
    fun onlyExplicitPermittedRemovalCanClearTheCrop() {
        val draft = CropDraft(editor)
        assertFalse(draft.canSave)
        assertFalse(draft.select(editor.fullFrame).canSave)
        assertEquals(draft, draft.remove())
        val allowed = CropDraft(editor.copy(permissions = permissions.copy(canDelete = true)))
        assertFalse(allowed.select(editor.fullFrame).canSave)
        assertTrue(allowed.remove().canSave)
        assertEquals(CropChange.Remove, allowed.remove().change)
        assertFalse(allowed.remove().select(editor.fullFrame).canSave)
    }

    @Test
    fun pendingWritePinsTheSelectionAndFailureKeepsTheDirtyDraft() = runTest {
        val entered = CompletableDeferred<CropChange>()
        val result = CompletableDeferred<CropSaveResult>()
        var calls = 0
        val tools = CropTools(permissions, { _, _ -> Result.success(editor) }, { _, change ->
            calls++
            entered.complete(change)
            result.await()
        }, { _, _ -> error("Unexpected refresh") })
        val model = CropEditorViewModel("a", permissions)
        model.load(tools)
        val initial = assertNotNull(model.state.draft)
        val changed = initial.select(AssetCrop(0, 0, 100, 100))
        model.update(changed)
        val pending = async { model.save(tools) }
        assertEquals(changed.change, entered.await())
        assertTrue(model.state.saving)
        model.update(initial)
        model.dismiss { fail("Dismissed during save") }
        model.load(tools)
        model.save(tools)
        assertEquals(1, calls)
        result.complete(CropSaveResult.Conflict)
        pending.await()
        assertEquals(CropSaveResult.Conflict, model.state.result)
        assertEquals(changed, model.state.draft)
        model.dismiss { fail("Skipped discard confirmation") }
        assertTrue(model.state.confirmDiscard)
        model.keepEditing()
        model.update(initial)
        var closed = false
        model.dismiss { closed = true }
        assertTrue(closed)
    }

    @Test
    fun mismatchedLoadCannotEnableSaving() = runTest {
        val tools = CropTools(permissions, { _, _ -> Result.success(editor.copy(assetId = "b")) },
            { _, _ -> fail("Wrong asset saved") }, { _, _ -> false })
        val model = CropEditorViewModel("a", permissions)
        model.load(tools)
        assertEquals(CropUnavailable.SOURCE_CHANGED, model.state.unavailable)
        assertNull(model.state.draft)
        model.save(tools)
    }
}
