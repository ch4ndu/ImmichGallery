package com.udnahc.immichgallery.ui.screen.crop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.udnahc.immichgallery.data.model.ExifInfo
import com.udnahc.immichgallery.data.model.orientedDimensions
import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.CropTransform
import com.udnahc.immichgallery.domain.model.CropTransform.Mirror.HORIZONTAL
import com.udnahc.immichgallery.domain.model.CropTransform.Mirror.VERTICAL
import com.udnahc.immichgallery.domain.model.CropTransform.Rotate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CropGeometryTest {
    @Test
    fun orientedExifAndOrderedTransformsMapFixedPixelsInBothDirections() {
        val exif = ExifInfo(exifImageWidth = 200, exifImageHeight = 400, orientation = "6")
        val (width, height) = requireNotNull(exif.orientedDimensions())
        assertEquals(400 to 200, width to height)
        val source = Offset(20f, 30f)
        fun verify(expected: Offset, vararg transforms: CropTransform) {
            val size = if (transforms.contains(Rotate(90)) || transforms.contains(Rotate(270))) {
                Size(200f, 400f)
            } else Size(400f, 200f)
            val geometry = CropGeometry(width, height, transforms.toList(), size)
            assertEquals(expected, geometry.display(source))
            assertEquals(source, geometry.source(expected))
        }
        verify(Offset(380f, 30f), HORIZONTAL)
        verify(Offset(20f, 170f), VERTICAL)
        verify(Offset(380f, 170f), Rotate(180))
        verify(Offset(30f, 380f), Rotate(270))
        verify(Offset(170f, 20f), Rotate(90))
        verify(Offset(30f, 20f), Rotate(90), HORIZONTAL)
        verify(Offset(170f, 380f), HORIZONTAL, Rotate(90))
        verify(Offset(30f, 20f), VERTICAL, Rotate(90))
    }

    @Test
    fun letterboxingZoomPanAndResizeKeepSelectionInSourcePixels() {
        val selection = AssetCrop(100, 50, 150, 80)
        val initial = CropGeometry(400, 200, emptyList(), Size(200f, 200f))
        assertEquals(Rect(50f, 75f, 125f, 115f), initial.display(selection))
        val view = initial.navigate(Offset(100f, 100f), Offset(30f, -20f), 3f)
        val zoomed = CropGeometry(400, 200, emptyList(), Size(200f, 200f), view)
        assertEquals(selection, zoomed.selection(Rect(-20f, 5f, 205f, 125f)))
        val resized = CropGeometry(400, 200, emptyList(), Size(800f, 400f))
        assertEquals(selection, resized.selection(Rect(200.4f, 99.7f, 499.8f, 260.1f)))
        assertEquals(AssetCrop(0, 0, 400, 200), resized.selection(Rect(-20f, -1f, 999f, 440f)))
        assertEquals(AssetCrop(399, 199, 1, 1), resized.selection(Rect(800f, 400f, 801f, 401f)))
    }

    @Test
    fun handlesMoveAndResizeAgainstImageBoundsWithDisplayOrientedPresets() {
        val g = CropGeometry(400, 200, listOf(Rotate(90)), Size(200f, 400f))
        val square = g.preset(AssetCrop(0, 0, 400, 200), 1f)
        assertEquals(AssetCrop(100, 0, 200, 200), square)
        assertEquals(0.5f, CropPreset.ORIGINAL.ratio(g))
        val rect = g.display(square)
        for (handle in CropHandle.entries.filter { it != CropHandle.PAN }) {
            assertEquals(handle, rect.handleAt(handle.position(rect), 24f))
            assertTrue(g.drag(rect, handle, Offset(-500f, 500f), null).fits(400, 200))
        }
        assertEquals(CropHandle.PAN, rect.handleAt(Offset.Zero, 24f))
        assertEquals(AssetCrop(200, 0, 200, 200), g.drag(rect, CropHandle.MOVE, Offset(50f, 160f), null))
        assertEquals(AssetCrop(100, 40, 200, 160), g.drag(rect, CropHandle.RIGHT, Offset(-40f, 0f), null))
        assertEquals(AssetCrop(100, 40, 160, 160), g.drag(rect, CropHandle.BOTTOM_RIGHT, Offset(-40f, 0f), 1f))
    }
}
