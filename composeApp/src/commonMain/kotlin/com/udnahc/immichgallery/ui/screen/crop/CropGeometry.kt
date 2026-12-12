package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.CropTransform
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class CropHandle(val x: Int, val y: Int) {
    TOP_LEFT(-1, -1), TOP(0, -1), TOP_RIGHT(1, -1), RIGHT(1, 0),
    BOTTOM_RIGHT(1, 1), BOTTOM(0, 1), BOTTOM_LEFT(-1, 1), LEFT(-1, 0),
    MOVE(0, 0), PAN(0, 0);

    fun position(rect: Rect) = rect.center + Offset(x * rect.width / 2, y * rect.height / 2)
}

internal fun Rect.handleAt(point: Offset, radius: Float): CropHandle {
    val closest = CropHandle.entries.filter { it.x != 0 || it.y != 0 }
        .minBy { (it.position(this) - point).getDistanceSquared() }
    return when {
        (closest.position(this) - point).getDistance() <= min(radius, min(width, height) * .35f) -> closest
        contains(point) -> CropHandle.MOVE
        else -> CropHandle.PAN
    }
}

internal data class CropViewport(val zoom: Float = 1f, val pan: Offset = Offset.Zero)

// Source coordinates already include EXIF orientation. Work around the center
// so the inverse also handles mirrors before or after a quarter turn.
internal class CropGeometry(
    private val width: Int,
    private val height: Int,
    transforms: List<CropTransform>,
    private val viewport: Size,
    view: CropViewport = CropViewport()
) {
    val angle = transforms.filterIsInstance<CropTransform.Rotate>().singleOrNull()?.angle ?: 0
    val swapped = angle == 90 || angle == 270
    val outputWidth = if (swapped) height else width
    val outputHeight = if (swapped) width else height
    val originalRatio = outputWidth.toFloat() / outputHeight
    val flipX: Float
    val flipY: Float

    init {
        var rotated = false
        var x = 1f
        var y = 1f
        for (transform in transforms) {
            if (transform is CropTransform.Rotate) rotated = swapped
            else if ((transform == CropTransform.Mirror.HORIZONTAL) != rotated) x = -x
            else y = -y
        }
        flipX = x
        flipY = y
    }

    private val fit = min(viewport.width / outputWidth, viewport.height / outputHeight)
    val scale = fit * view.zoom
    val sourceSize = Size(width * scale, height * scale)
    private val middle = Offset(viewport.width / 2, viewport.height / 2)
    private val origin = Offset(width / 2f, height / 2f)
    val center = middle + clampPan(view.pan, view.zoom)
    val bounds = centeredRect(center, Size(outputWidth * scale, outputHeight * scale))

    private fun clampPan(pan: Offset, zoom: Float): Offset {
        val limitX = max(0f, (outputWidth * fit * zoom - viewport.width) / 2)
        val limitY = max(0f, (outputHeight * fit * zoom - viewport.height) / 2)
        return Offset(pan.x.coerceIn(-limitX, limitX), pan.y.coerceIn(-limitY, limitY))
    }

    fun navigate(focus: Offset, delta: Offset, factor: Float): CropViewport {
        val zoom = (scale / fit * factor).coerceIn(1f, 12f)
        val pan = focus + delta + (center - focus) * (zoom * fit / scale) - middle
        return CropViewport(zoom, clampPan(pan, zoom))
    }

    private fun rotate(p: Offset, degrees: Int) = when (degrees) {
        90 -> Offset(-p.y, p.x)
        180 -> -p
        270 -> Offset(p.y, -p.x)
        else -> p
    }

    private fun mirror(p: Offset) = Offset(p.x * flipX, p.y * flipY)

    fun display(point: Offset) = center + rotate(mirror(point - origin), angle) * scale

    fun source(point: Offset) = origin + mirror(rotate((point - center) / scale, 360 - angle))

    fun display(selection: AssetCrop): Rect {
        val start = Offset(selection.x.toFloat(), selection.y.toFloat())
        val end = start + Offset(selection.width.toFloat(), selection.height.toFloat())
        return orderedRect(display(start), display(end))
    }

    fun selection(rect: Rect): AssetCrop {
        val source = orderedRect(source(rect.topLeft), source(rect.bottomRight))
        val x = source.left.roundToInt().coerceIn(0, width - 1)
        val y = source.top.roundToInt().coerceIn(0, height - 1)
        val right = source.right.roundToInt().coerceIn(x + 1, width)
        val bottom = source.bottom.roundToInt().coerceIn(y + 1, height)
        return AssetCrop(x, y, right - x, bottom - y)
    }

    fun preset(selection: AssetCrop, ratio: Float): AssetCrop {
        val current = display(selection)
        val w = min(current.width, current.height * ratio)
        return this.selection(centeredRect(current.center, Size(w, w / ratio)))
    }

    fun drag(start: Rect, handle: CropHandle, delta: Offset, ratio: Float?): AssetCrop {
        if (handle == CropHandle.MOVE) {
            val x = start.left.plus(delta.x).coerceIn(bounds.left, max(bounds.left, bounds.right - start.width))
            val y = start.top.plus(delta.y).coerceIn(bounds.top, max(bounds.top, bounds.bottom - start.height))
            return selection(Rect(Offset(x, y), start.size))
        }
        val anchor = start.center - Offset(handle.x * start.width / 2, handle.y * start.height / 2)
        fun available(direction: Int, value: Float, low: Float, high: Float): Float = when (direction) {
            -1 -> value - low
            1 -> high - value
            else -> 2 * min(value - low, high - value)
        }.coerceAtLeast(scale)
        val maxW = available(handle.x, anchor.x, bounds.left, bounds.right)
        val maxH = available(handle.y, anchor.y, bounds.top, bounds.bottom)
        var w = (start.width + handle.x * delta.x).coerceIn(scale, maxW)
        var h = (start.height + handle.y * delta.y).coerceIn(scale, maxH)
        if (ratio != null) {
            val byHeight = handle.x == 0 || (handle.y != 0 && abs(delta.y * ratio) > abs(delta.x))
            val limit = min(maxW, maxH * ratio)
            w = (if (byHeight) h * ratio else w).coerceIn(min(limit, max(scale, scale * ratio)), limit)
            h = w / ratio
        }
        val center = anchor + Offset(handle.x * w / 2, handle.y * h / 2)
        return selection(centeredRect(center, Size(w, h)))
    }
}

private fun orderedRect(a: Offset, b: Offset) =
    Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))

private fun centeredRect(center: Offset, size: Size) =
    Rect(center - Offset(size.width / 2, size.height / 2), size)
