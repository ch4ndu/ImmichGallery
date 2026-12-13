package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import com.udnahc.immichgallery.ui.theme.Dimens
import immichgallery.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

// Reuse the decoded editor input. Clip in output space so no pixels
// outside the selection appear in the viewer or the grid.
@Composable
internal fun CroppedPreview(
    preview: CropPreview,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    description: String? = null
) {
    val context = LocalPlatformContext.current
    val painter = remember(preview, context) {
        val source = preview.source.asPainter(context)
        val editor = preview.draft.editor
        val crop = preview.draft.selection
        val geometry = CropGeometry(editor.width, editor.height, editor.edits.transforms,
            Size(editor.width.toFloat(), editor.height.toFloat()))
        val selection = geometry.display(crop)
        object : Painter() {
            override val intrinsicSize = selection.size

            override fun DrawScope.onDraw() {
                clipRect {
                    withTransform({
                        scale(size.width / selection.width, size.height / selection.height, Offset.Zero)
                        translate(-selection.left, -selection.top)
                    }) { drawCropSource(source, geometry) }
                }
            }
        }
    }
    Image(painter, description, modifier, contentScale = contentScale)
}

private fun DrawScope.drawCropSource(painter: Painter, geometry: CropGeometry) {
    withTransform({
        translate(geometry.center.x, geometry.center.y)
        rotate(geometry.angle.toFloat(), Offset.Zero)
        scale(geometry.flipX, geometry.flipY, Offset.Zero)
        translate(-geometry.sourceSize.width / 2, -geometry.sourceSize.height / 2)
    }) {
        with(painter) { draw(geometry.sourceSize) }
    }
}

@Composable
internal fun CropOverlay(
    painter: Painter,
    draft: CropDraft,
    geometry: CropGeometry,
    enabled: Boolean,
    dimensions: String,
    onDraft: (CropDraft) -> Unit,
    onView: (CropViewport) -> Unit,
    modifier: Modifier
) {
    val latest by rememberUpdatedState(draft)
    val projection by rememberUpdatedState(geometry)
    val navigate by rememberUpdatedState(onView)
    val radius = with(LocalDensity.current) { Dimens.iconSize.toPx() }
    val selection = geometry.display(draft.selection)
    val description = stringResource(Res.string.crop_selection)
    fun nudge(handle: CropHandle, x: Float, y: Float): Boolean {
        if (!enabled) return false
        val delta = Offset(x, y) * geometry.scale
        onDraft(draft.select(geometry.drag(selection, handle, delta, draft.preset.ratio(geometry))))
        return true
    }
    val actions = listOf(
        CustomAccessibilityAction(stringResource(Res.string.crop_left)) { nudge(CropHandle.MOVE, -1f, 0f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_right)) { nudge(CropHandle.MOVE, 1f, 0f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_up)) { nudge(CropHandle.MOVE, 0f, -1f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_down)) { nudge(CropHandle.MOVE, 0f, 1f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_narrow)) { nudge(CropHandle.RIGHT, -1f, 0f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_widen)) { nudge(CropHandle.RIGHT, 1f, 0f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_shorten)) { nudge(CropHandle.BOTTOM, 0f, -1f) },
        CustomAccessibilityAction(stringResource(Res.string.crop_taller)) { nudge(CropHandle.BOTTOM, 0f, 1f) }
    )
    Canvas(
        modifier.clipToBounds().semantics {
            contentDescription = description
            stateDescription = dimensions
            customActions = actions
        }.pointerInput(enabled, draft.editor, radius) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = projection
                val initial = latest
                val rect = start.display(initial.selection)
                val handle = rect.handleAt(down.position, radius)
                var navigating = handle == CropHandle.PAN || currentEvent.buttons.isSecondaryPressed
                var moved = false
                down.consume()
                do {
                    val event = awaitPointerEvent()
                    val active = event.changes.filter { it.pressed }
                    if (active.size > 1) navigating = true
                    if (navigating) {
                        if (active.isEmpty()) break
                        val focus = event.calculateCentroid(useCurrent = false)
                        if (focus != Offset.Unspecified) {
                            navigate(projection.navigate(focus, event.calculatePan(), event.calculateZoom()))
                        }
                    } else {
                        // Always drag from the original down position. Rounding
                        // each incremental pointer delta loses sub-pixel motion.
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        val movement = pointer.position - down.position
                        if (movement != Offset.Zero) {
                            moved = true
                            val crop = start.drag(rect, handle, movement, initial.preset.ratio(start))
                            onDraft(initial.select(crop))
                        } else if (moved) {
                            onDraft(initial)
                        }
                    }
                    event.changes.forEach { it.consume() }
                    if (active.isEmpty()) break
                } while (true)
            }
        }.pointerInput(enabled, draft.editor) {
            if (!enabled) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val change = event.changes.first()
                    val factor = if (change.scrollDelta.y < 0f) 1.15f else 1f / 1.15f
                    navigate(projection.navigate(change.position, Offset.Zero, factor))
                    change.consume()
                }
            }
        }
    ) {
        drawCropSource(painter, geometry)
        val surround = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(Offset.Zero, size))
            addRect(selection)
        }
        drawPath(surround, Color.Black.copy(alpha = .62f))
        drawRect(Color.White, selection.topLeft, selection.size, style = Stroke(1.5f * density))
        for (index in 1..2) {
            val x = selection.left + index * selection.width / 3
            val y = selection.top + index * selection.height / 3
            val grid = Color.White.copy(alpha = .6f)
            drawLine(grid, Offset(x, selection.top), Offset(x, selection.bottom), density)
            drawLine(grid, Offset(selection.left, y), Offset(selection.right, y), density)
        }
        for (handle in CropHandle.entries) {
            if (handle == CropHandle.MOVE || handle == CropHandle.PAN) continue
            val position = handle.position(selection)
            drawCircle(Color.Black.copy(alpha = .6f), 6f * density, position)
            drawCircle(Color.White, 5f * density, position)
        }
    }
}
