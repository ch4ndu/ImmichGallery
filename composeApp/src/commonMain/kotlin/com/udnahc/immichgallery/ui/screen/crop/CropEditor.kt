package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.canDrawGalleryImages
import com.udnahc.immichgallery.domain.model.*
import com.udnahc.immichgallery.ui.component.thumbnailEnvironment
import com.udnahc.immichgallery.ui.component.uncachedPreview
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.PlatformBackHandler
import immichgallery.composeapp.generated.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun CropEditor(
    session: CropEditorSession,
    model: CropEditorViewModel,
    onRetryTimelineBucket: (() -> Unit)? = null,
    onClosed: () -> Unit
) {
    val tools = LocalCropTools.current?.takeIf { it.permissions == model.permissions }
    val latestOnClosed by rememberUpdatedState(onClosed)
    val close: () -> Unit = {
        if (session.editor === model) {
            session.close(model)
            latestOnClosed()
        }
    }
    val state = model.state
    val focus = remember { FocusRequester() }
    var editorFocus by remember { mutableStateOf<FocusState?>(null) }
    var pressed by remember { mutableStateOf<Key?>(null) }
    val draft = state.draft
    val context = LocalPlatformContext.current
    val environment = thumbnailEnvironment()
    val loader = environment.loader.takeIf { tools != null }
    val published = environment.edits[model.id]?.image
    val accepted = state.result is CropSaveResult.Accepted
    // The write can finish a frame before the shared lookup changes. Never
    // remount the viewer or its prefetcher under the previous cache identity.
    LaunchedEffect(model, accepted, published, loader) {
        if (accepted && loader != null && published != null && published.session == model.permissions.session &&
            published.assetId == model.id && published.revision != draft?.editor?.revision
        ) {
            val saved = (state.result as? CropSaveResult.Accepted)?.state?.image
            val preview = session.savingPreview
            if (tools != null && saved?.revision == published.revision && preview != null) {
                tools.savedPreview = published to preview
            }
            close()
        }
    }
    var previewAttempt by remember(model) { mutableIntStateOf(0) }
    var preview by remember(model, loader) { mutableStateOf<Image?>(null) }
    var previewFailed by remember(model, loader) { mutableStateOf(false) }
    val active = LocalAppActive.current
    LaunchedEffect(active, state.confirmDiscard, editorFocus?.hasFocus, preview != null) {
        if (!active || state.confirmDiscard) {
            pressed = null
        } else if (editorFocus?.hasFocus != true) {
            // Let the menu or dialog finish restoring focus. Keep any control
            // the user has already reached by keyboard.
            withFrameNanos { }
            if (editorFocus?.hasFocus != true) focus.requestFocus()
        }
    }
    val savingPreview = session.savingPreview?.takeIf { state.saving || accepted }
    LaunchedEffect(draft?.editor, loader, active, previewAttempt, savingPreview) {
        if (draft == null || loader == null || !active || preview != null || savingPreview != null) return@LaunchedEffect
        previewFailed = false
        val request = ImageRequest.Builder(context).uncachedPreview(draft.editor.previewUrl).build()
        preview = withContext(Dispatchers.IO) {
            (loader.execute(request) as? SuccessResult)?.image?.takeIf { it.width > 0 && it.height > 0 }
        }
        previewFailed = preview == null
    }
    val acceptedWithoutCache = state.result == CropSaveResult.AcceptedCacheFailed
    val busy = state.saving || accepted
    val canSave = active && preview != null && draft?.canSave == true && !busy &&
        !state.confirmDiscard && !acceptedWithoutCache
    val save: () -> Unit = {
        val image = preview
        if (canSave && tools != null && image != null && draft != null) {
            session.save(model, tools, CropPreview(image, draft))
        }
    }
    val cancel: () -> Unit = {
        if (!busy) {
            if (acceptedWithoutCache) close() else model.dismiss(close)
        }
    }
    // Complete shortcuts on release so the next surface never receives the
    // second half of the press that opened it.
    val shortcut: (KeyEvent) -> Boolean = { event ->
        val key = event.key
        when {
            state.confirmDiscard || !active -> false
            key != Key.Escape && key != Key.Enter && key != Key.NumPadEnter -> false
            event.type == KeyEventType.KeyDown -> {
                if (!busy && (key == Key.Escape || canSave)) pressed = key
                true
            }
            event.type == KeyEventType.KeyUp && pressed == key -> {
                pressed = null
                if (key == Key.Escape) cancel() else save()
                true
            }
            else -> false
        }
    }
    PlatformBackHandler(enabled = !state.confirmDiscard, onBack = cancel)
    Surface(
        modifier = Modifier.fillMaxSize().focusRequester(focus)
            .onFocusChanged {
                editorFocus = it
                if (!it.hasFocus) pressed = null
            }
            .onPreviewKeyEvent { event ->
                (event.key == Key.Escape || editorFocus?.isFocused == true || pressed == event.key) && shortcut(event)
            }
            .focusable().pointerInput(Unit) { detectTapGestures { } },
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Dimens.mediumSpacing),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = cancel, enabled = !busy) {
                    Text(stringResource(if (acceptedWithoutCache) Res.string.back else Res.string.cancel))
                }
                Spacer(Modifier.weight(1f))
                if (busy && onRetryTimelineBucket == null) CircularProgressIndicator(Modifier.size(Dimens.iconSize))
                Button(onClick = save, enabled = canSave) { Text(stringResource(Res.string.crop_save)) }
            }
            val image = preview
            when {
                savingPreview != null && canDrawGalleryImages && environment.ownerEpoch == model.permissions.session.ownerEpoch &&
                    LocalCropTools.current?.permissionsPending != true -> {
                    CroppedPreview(savingPreview, Modifier.fillMaxWidth().weight(1f),
                        description = savingPreview.draft.editor.fileName)
                    if (onRetryTimelineBucket != null) {
                        TextButton(onClick = onRetryTimelineBucket) { Text(stringResource(Res.string.retry)) }
                    }
                }
                onRetryTimelineBucket != null || state.unavailable != null || previewFailed -> {
                    val message = if (onRetryTimelineBucket != null) {
                        Res.string.error_load_timeline
                    } else when (state.unavailable) {
                        CropUnavailable.ACCESS -> Res.string.crop_access
                        CropUnavailable.WRONG_OWNER -> Res.string.crop_owner
                        CropUnavailable.UNSUPPORTED_MEDIA -> Res.string.crop_unsupported
                        CropUnavailable.UNSUPPORTED_EDITS -> Res.string.crop_edits_unsupported
                        CropUnavailable.MISSING_DIMENSIONS -> Res.string.crop_dimensions_missing
                        CropUnavailable.SOURCE_CHANGED -> Res.string.crop_conflict
                        else -> Res.string.crop_load_failed
                    }
                    Column(Modifier.fillMaxSize().padding(Dimens.screenPadding),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(message))
                        // Retrying the month only restores the viewer source, even after an accepted save.
                        TextButton(
                            enabled = onRetryTimelineBucket != null || (tools != null && !busy),
                            onClick = {
                                when {
                                    onRetryTimelineBucket != null -> onRetryTimelineBucket()
                                    previewFailed -> previewAttempt++
                                    tools != null -> session.retry(model, tools)
                                }
                            }
                        ) { Text(stringResource(Res.string.retry)) }
                    }
                }
                image == null || draft == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                else -> {
                    val error = when (state.result) {
                        CropSaveResult.Conflict -> Res.string.crop_conflict
                        CropSaveResult.UnknownOutcome -> Res.string.crop_unknown
                        CropSaveResult.AcceptedCacheFailed -> Res.string.crop_cache_failed
                        CropSaveResult.Failed, CropSaveResult.Busy, CropSaveResult.Invalid -> Res.string.crop_save_failed
                        else -> null
                    }
                    if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = Dimens.screenPadding))
                    CropWorkspace(image, draft, !busy && !acceptedWithoutCache, model::update, shortcut)
                }
            }
        }
    }
    if (state.confirmDiscard) {
        AlertDialog(
            onDismissRequest = model::keepEditing,
            title = { Text(stringResource(Res.string.crop_discard_title)) },
            confirmButton = { TextButton(onClick = close) { Text(stringResource(Res.string.crop_discard)) } },
            dismissButton = { TextButton(onClick = model::keepEditing) { Text(stringResource(Res.string.crop_keep)) } }
        )
    }
}

@Composable
private fun ColumnScope.CropWorkspace(
    image: Image,
    draft: CropDraft,
    enabled: Boolean,
    onDraft: (CropDraft) -> Unit,
    shortcut: (KeyEvent) -> Boolean
) {
    val editor = draft.editor
    val context = LocalPlatformContext.current
    val painter = remember(image, context) { image.asPainter(context) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var view by remember(size) { mutableStateOf(CropViewport()) }
    val geometry = remember(editor, size, view) {
        CropGeometry(editor.width, editor.height, editor.edits.transforms, size.toSize(), view)
    }
    val crop = draft.selection
    val dimensions = stringResource(Res.string.detail_dimensions,
        if (geometry.swapped) crop.height else crop.width, if (geometry.swapped) crop.width else crop.height)
    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black).onSizeChanged { size = it }) {
        if (size.width > 0 && size.height > 0) {
            CropOverlay(painter, draft, geometry, enabled, dimensions, onDraft, { view = it }, Modifier.fillMaxSize())
        }
        Text(dimensions, color = Color.White, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.TopCenter).background(Color.Black.copy(alpha = .65f))
                .padding(Dimens.smallSpacing))
    }
    val hint = when {
        draft.removing -> Res.string.crop_removing
        editor.edits.crop != null && !editor.canRemove -> Res.string.crop_delete_required
        editor.edits.crop != null && draft.selection == editor.fullFrame -> Res.string.crop_explicit_remove
        else -> Res.string.crop_gestures
    }
    Text(stringResource(hint), style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = Dimens.screenPadding))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Dimens.mediumSpacing),
        horizontalArrangement = Arrangement.spacedBy(Dimens.smallSpacing)) {
        for (preset in CropPreset.entries) {
            val selected = draft.preset == preset
            val presetFocus = remember { FocusRequester() }
            FilterChip(
                selected = selected, enabled = enabled && size.width > 0 && size.height > 0,
                // An unselected chip still uses Enter to select its ratio.
                modifier = Modifier.focusRequester(presetFocus).onPreviewKeyEvent { selected && shortcut(it) },
                onClick = {
                    presetFocus.requestFocus()
                    val ratio = preset.ratio(geometry)
                    val selection = if (ratio == null) draft.selection else geometry.preset(draft.selection, ratio)
                    onDraft(draft.select(selection).copy(preset = preset))
                },
                label = { Text(stringResource(preset.label())) }
            )
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Dimens.mediumSpacing)) {
        TextButton(enabled = enabled, onClick = {
            view = CropViewport()
            onDraft(CropDraft(editor))
        }) { Text(stringResource(Res.string.crop_reset)) }
        if (editor.edits.crop != null) {
            TextButton(enabled = enabled && editor.canRemove && !draft.removing, onClick = {
                view = CropViewport()
                onDraft(draft.remove())
            }) { Text(stringResource(Res.string.crop_remove)) }
        }
        TextButton(enabled = enabled && view.zoom > 1f, onClick = { view = CropViewport() }) {
            Text(stringResource(Res.string.crop_fit))
        }
        TextButton(enabled = enabled && view.zoom < 12f && size.width > 0 && size.height > 0, onClick = {
            view = geometry.navigate(geometry.display(draft.selection).center, Offset.Zero, 1.5f)
        }) { Text(stringResource(Res.string.crop_zoom)) }
    }
}

private fun CropPreset.label() = when (this) {
    CropPreset.FREE -> Res.string.crop_free
    CropPreset.ORIGINAL -> Res.string.crop_original
    CropPreset.SQUARE -> Res.string.crop_square
    CropPreset.FOUR_THREE -> Res.string.crop_four_three
    CropPreset.THREE_FOUR -> Res.string.crop_three_four
    CropPreset.THREE_TWO -> Res.string.crop_three_two
    CropPreset.TWO_THREE -> Res.string.crop_two_three
    CropPreset.SIXTEEN_NINE -> Res.string.crop_sixteen_nine
    CropPreset.NINE_SIXTEEN -> Res.string.crop_nine_sixteen
}

@Composable
internal fun CropRefreshBar(image: AssetEditRevision, showControls: Boolean, modifier: Modifier = Modifier) {
    val tools = LocalCropTools.current
    if (tools == null || !showControls) {
        if (image.needsRefresh) {
            Text(stringResource(Res.string.crop_pending), color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = modifier.background(Color.Black.copy(alpha = .76f)).padding(Dimens.smallSpacing))
        }
        return
    }
    Row(modifier.fillMaxWidth().background(Color.Black.copy(alpha = .76f))
        .padding(horizontal = Dimens.mediumSpacing), verticalAlignment = Alignment.CenterVertically) {
        if (image.needsRefresh) Text(
            stringResource(Res.string.crop_saved), color = Color.White,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
        ) else Spacer(Modifier.weight(1f))
        RefreshImageButton(image, tools, compact = false)
    }
}

@Composable
internal fun ProvisionalThumbnail(image: AssetEditRevision, allowRefresh: Boolean) {
    val tools = LocalCropTools.current
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (allowRefresh && tools != null) RefreshImageButton(image, tools, compact = true)
        else Icon(painterResource(Res.drawable.ic_crop), stringResource(Res.string.crop_pending))
    }
}

// One refresh per pending revision, independent of the viewer and lazy grid
// lifetimes. Restoring several unfinished edits must not flood the image loader.
@Composable
internal fun RefreshPendingCrops(online: Boolean) {
    if (!LocalAppActive.current) return
    val tools = LocalCropTools.current ?: return
    val environment = thumbnailEnvironment()
    val loader = environment.loader ?: return
    val context = LocalPlatformContext.current
    val permits = remember(tools) { Semaphore(2) }
    for (edit in environment.edits.values) {
        val image = edit.image
        if (!image.needsRefresh || image.session.ownerEpoch != environment.ownerEpoch) continue
        key(image) {
            LaunchedEffect(tools, loader, online, tools.refreshRequest, edit.geometry?.aspectRatio) {
                permits.withPermit { tools.refreshPreview(edit, loader, context) }
            }
        }
    }
}

private suspend fun CropTools.refreshPreview(edit: AssetEditState, loader: ImageLoader, context: PlatformContext): Boolean {
    val image = edit.image
    if (refreshing[image]?.isActive == true) return false
    val job = currentCoroutineContext().job
    refreshing[image] = job
    try {
        return withContext(Dispatchers.IO) {
            refresh(image) { url ->
                val result = loader.execute(ImageRequest.Builder(context).uncachedPreview(url).build())
                if (result !is SuccessResult) return@refresh false
                val width = result.image.width
                val height = result.image.height
                val aspect = edit.geometry?.aspectRatio
                // A stale server fallback can decode successfully. Allow integer
                // rounding when Immich or Coil scales the preview.
                width > 0 && height > 0 && (aspect == null ||
                    kotlin.math.abs(width - height * aspect) <= 2f * maxOf(1f, aspect))
            }
        }
    } finally {
        if (refreshing[image] === job) refreshing.remove(image)
    }
}

@Composable
private fun RefreshImageButton(image: AssetEditRevision, tools: CropTools, compact: Boolean) {
    val environment = thumbnailEnvironment()
    val loader = environment.loader ?: return
    val context = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    val pending = image in tools.refreshing
    var failed by remember(image) { mutableStateOf(false) }
    val active = LocalAppActive.current
    val refresh: () -> Unit = {
        if (active && !pending) {
            scope.launch {
                val edit = environment.edits[image.assetId] ?: return@launch
                if (edit.image == image) failed = !tools.refreshPreview(edit, loader, context)
            }
        }
    }
    when {
        pending -> CircularProgressIndicator(Modifier.size(Dimens.iconSize))
        compact -> IconButton(enabled = active, onClick = refresh) {
            Icon(painterResource(Res.drawable.ic_refresh),
                stringResource(if (failed) Res.string.crop_refresh_failed else Res.string.crop_refresh))
        }
        else -> TextButton(enabled = active, onClick = refresh) {
            Text(stringResource(if (failed) Res.string.crop_refresh_failed else Res.string.crop_refresh), color = Color.White)
        }
    }
}
