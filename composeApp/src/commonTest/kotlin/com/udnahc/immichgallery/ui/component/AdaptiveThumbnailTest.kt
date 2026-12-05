package com.udnahc.immichgallery.ui.component

import androidx.compose.ui.unit.IntSize
import coil3.size.Scale
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptiveThumbnailTest {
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
