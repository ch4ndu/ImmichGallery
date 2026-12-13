package com.udnahc.immichgallery.ui.component

import androidx.compose.ui.unit.IntSize
import coil3.size.Scale
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.SavedCropGeometry
import com.udnahc.immichgallery.domain.model.withEditGeometry
import kotlin.test.assertNull
import kotlin.test.assertSame
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptiveThumbnailTest {
    @Test
    fun pendingRevisionCannotRefetchOnRepeatedCellFilmstripOrCoverBinds() {
        val asset = Asset("a", AssetType.IMAGE, "a.jpg", "", "https://server/api/assets/a/thumbnail?size=thumbnail", "original")
        val pending = AssetEditRevision("a", "saved", true, SessionOperationStamp(1, 2))
        val state = AssetEditState(pending, SavedCropGeometry(1f, true, emptyList()))
        val sizes = ThumbnailSizes()
        val target = IntSize(600, 600)
        repeat(3) {
            val source = asset.thumbnailSource(state)
            assertNull(source.select(target, true, sizes))
            assertNull(source.select(target, false, sizes, thumbnailOnly = true))
            assertNull(source.copy(aspectRatio = null).select(target, true, sizes))
            assertNull(source.viewerFallback(sizes))
            assertTrue(viewerImagePrefetchTargets(listOf(asset), target, mapOf("a" to state)).isEmpty())
        }
        val refreshed = state.copy(image = pending.copy(revision = "first", needsRefresh = false))
        val next = refreshed.copy(image = refreshed.image.copy(revision = "second"))
        val before = assertNotNull(asset.thumbnailSource(refreshed).select(target, true, sizes))
        val after = assertNotNull(asset.thumbnailSource(next).select(target, true, sizes))
        assertNotEquals(before.diskKey, after.diskKey)
        assertTrue(before.url.endsWith("&c=first"))
        assertTrue(after.url.endsWith("&c=second"))
        assertNotEquals(before.memoryKey, after.memoryKey)
        val assets = listOf(asset.copy(id = "other"), asset)
        val projected = assets.withEditGeometry(mapOf("a" to refreshed))
        assertSame(assets.first(), projected.first())
        assertTrue(projected.last().isEdited)
        assertSame(projected, projected.withEditGeometry(mapOf("a" to next)))
        val changed = next.copy(geometry = SavedCropGeometry(2f, true, emptyList()))
        assertEquals(listOf(1f, 2f), projected.withEditGeometry(mapOf("a" to changed)).map { it.aspectRatio })
    }

    @Test
    fun measuredDemandSelectsRenditionBeforeBucketingAndSeparatesEncodedVariants() {
        val source = ThumbnailSource(
            url = "https://server/api/assets/a/thumbnail?size=thumbnail&edited=true",
            aspectRatio = 2f
        )
        val sizes = ThumbnailSizes(reportedThumbnail = 512, reportedPreview = 1440)
        data class Case(
            val target: IntSize,
            val crop: Boolean,
            val rendition: ThumbnailRendition,
            val decode: IntSize,
            val scale: Scale,
            val aspectRatio: Float = 2f
        )
        val cases = listOf(
            Case(IntSize(700, 350), true, ThumbnailRendition.THUMBNAIL, IntSize(704, 352), Scale.FILL),
            Case(IntSize(350, 700), false, ThumbnailRendition.THUMBNAIL, IntSize(384, 192), Scale.FIT),
            Case(IntSize(350, 700), true, ThumbnailRendition.PREVIEW, IntSize(1408, 704), Scale.FILL),
            Case(IntSize(1024, 512), true, ThumbnailRendition.THUMBNAIL, IntSize(1024, 512), Scale.FILL),
            Case(IntSize(1024, 513), true, ThumbnailRendition.PREVIEW, IntSize(1088, 544), Scale.FILL),
            Case(IntSize(128, 2), false, ThumbnailRendition.THUMBNAIL, IntSize(128, 2), Scale.FIT, 64f)
        )
        val variants = cases.map { case ->
            val variant = assertNotNull(source.copy(aspectRatio = case.aspectRatio).select(case.target, case.crop, sizes))
            assertEquals(case.rendition, variant.rendition, case.toString())
            assertEquals(case.decode, variant.size, case.toString())
            assertEquals(case.scale, variant.scale, case.toString())
            variant
        }
        assertEquals(variants[0].diskKey, variants[3].diskKey)
        assertNotEquals(variants[0].memoryKey, variants[3].memoryKey)
        assertNotEquals(variants[0].diskKey, variants[2].diskKey)
        assertEquals(source.url.replace("size=thumbnail", "size=preview"), variants[2].url)
        assertNotEquals(variants[2].diskKey, source.diskKey(ThumbnailRendition.PREVIEW, ThumbnailSizes()))
        assertEquals(
            variants[2].diskKey,
            source.diskKey(ThumbnailRendition.PREVIEW, sizes.copy(reportedThumbnail = null))
        )

        val unknown = assertNotNull(source.copy(aspectRatio = null).select(
            IntSize(4000, 3000), crop = true, sizes = sizes.copy(reportedPreview = 5000)
        ))
        assertEquals(Scale.FIT, unknown.scale)
        assertTrue(unknown.size.width * unknown.size.height <= 4_000_000)
    }
}
