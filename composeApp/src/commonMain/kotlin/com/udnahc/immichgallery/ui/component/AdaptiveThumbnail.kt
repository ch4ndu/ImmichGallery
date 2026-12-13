package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import coil3.Image as CoilImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.InternalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.memory.MemoryCache
import coil3.network.CacheNetworkResponse
import coil3.network.HttpException
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.maxBitmapSize
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.canDrawGalleryImages
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.withEditGeometry
import com.udnahc.immichgallery.ui.screen.crop.ProvisionalThumbnail
import com.udnahc.immichgallery.ui.screen.crop.CroppedPreview
import com.udnahc.immichgallery.ui.screen.crop.LocalCropTools
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import com.udnahc.immichgallery.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.sqrt

private const val DECODE_BUCKET = 64
private const val MAX_DECODE_EDGE = 4096
private const val MAX_DECODE_PIXELS = 4_000_000
private const val UPGRADE_SETTLE_MS = 150L
private const val GRID_CACHE_LIMIT = 512
private val ViewerThumbnailFallbackSize = IntSize(256, 256)

internal enum class ThumbnailRendition { THUMBNAIL, PREVIEW, SINGLE }

internal data class ThumbnailSource(
    val url: String,
    val identity: String = url,
    val aspectRatio: Float? = null,
    val assetId: String? = null,
    val revision: AssetEditRevision? = null,
    val isEdited: Boolean = false
) {
    private val hasRenditions = url.substringBefore('?').substringAfterLast("/api/assets/", "")
        .matches(AssetThumbnailPath) && url.substringAfter('?', "").split('&').contains("size=thumbnail")

    fun select(
        target: IntSize,
        crop: Boolean,
        sizes: ThumbnailSizes,
        thumbnailOnly: Boolean = false
    ): ThumbnailVariant? {
        // Rebinding cells must never issue a stream of uncached requests
        // while the server is still generating derivatives.
        if (revision?.needsRefresh == true) return null
        if (target.width <= 0 || target.height <= 0) return null

        val ratio = aspectRatio?.takeIf { it > 0f && it.isFinite() }?.toDouble()
        val width = target.width.toDouble()
        val height = target.height.toDouble()
        val widthAtTargetHeight = height * (ratio ?: 1.0)
        val shortEdgeDemand: Double
        val shapeWidth: Double
        val shapeHeight: Double
        if (ratio == null) {
            // Fit the decoded source into a bounded square before applying the draw crop.
            shortEdgeDemand = maxOf(width, height)
            shapeWidth = 1.0
            shapeHeight = 1.0
        } else {
            val sourceWidth = if (crop) maxOf(width, widthAtTargetHeight)
                else minOf(width, widthAtTargetHeight)
            shortEdgeDemand = minOf(sourceWidth, sourceWidth / ratio)
            shapeWidth = maxOf(1.0, ratio)
            shapeHeight = maxOf(1.0, 1.0 / ratio)
        }

        val longEdgeFactor = maxOf(shapeWidth, shapeHeight)
        val maxShortEdge = minOf(
            MAX_DECODE_EDGE / longEdgeFactor,
            sqrt(MAX_DECODE_PIXELS / (shapeWidth * shapeHeight))
        )
        val rendition = when {
            !hasRenditions -> ThumbnailRendition.SINGLE
            thumbnailOnly || minOf(shortEdgeDemand, maxShortEdge) <= sizes.thumbnail ||
                sizes.preview <= sizes.thumbnail -> ThumbnailRendition.THUMBNAIL
            else -> ThumbnailRendition.PREVIEW
        }
        val sourceLimit = when (rendition) {
            ThumbnailRendition.THUMBNAIL -> sizes.thumbnail.toDouble()
            ThumbnailRendition.PREVIEW -> sizes.preview.toDouble()
            ThumbnailRendition.SINGLE -> maxShortEdge
        }
        val longEdgeBucket = ceil(shortEdgeDemand * longEdgeFactor / DECODE_BUCKET) * DECODE_BUCKET
        val decodeShortEdge = minOf(longEdgeBucket / longEdgeFactor, sourceLimit, maxShortEdge)
        val decodeSize = IntSize(
            (decodeShortEdge * shapeWidth).toInt().coerceIn(1, MAX_DECODE_EDGE),
            (decodeShortEdge * shapeHeight).toInt().coerceIn(1, MAX_DECODE_EDGE)
        )
        return ThumbnailVariant(
            url = if (rendition == ThumbnailRendition.PREVIEW) asPreviewUrl() else url,
            rendition = rendition,
            diskKey = diskKey(rendition, sizes),
            size = decodeSize,
            scale = if (crop && ratio != null) Scale.FILL else Scale.FIT
        )
    }

    fun diskKey(rendition: ThumbnailRendition, sizes: ThumbnailSizes): String {
        val namespace = when (rendition) {
            ThumbnailRendition.THUMBNAIL ->
                "thumbnail|${if (sizes.reportedThumbnail == null) "estimated" else "reported"}|${sizes.thumbnail}"
            ThumbnailRendition.PREVIEW ->
                "preview|${if (sizes.reportedPreview == null) "estimated" else "reported"}|${sizes.preview}"
            ThumbnailRendition.SINGLE -> "single"
        }
        return "adaptive-thumbnail|$namespace|$identity"
    }

    fun viewerFallback(sizes: ThumbnailSizes): ThumbnailVariant? =
        select(ViewerThumbnailFallbackSize, crop = false, sizes = sizes, thumbnailOnly = true)

    private fun asPreviewUrl(): String {
        val query = url.substringAfter('?').split('&').joinToString("&") {
            if (it == "size=thumbnail") "size=preview" else it
        }
        return "${url.substringBefore('?')}?$query"
    }

    private companion object {
        val AssetThumbnailPath = Regex("[^/]+/thumbnail")
    }
}

internal fun Asset.thumbnailSource(edit: AssetEditState? = null): ThumbnailSource {
    val current = withEditGeometry(edit)
    val revision = edit?.image?.takeIf { it.assetId == id }
    return ThumbnailSource(
        url = thumbnailUrl.withImageRevision(revision),
        identity = current.thumbnailCacheKey(revision),
        aspectRatio = current.aspectRatio,
        assetId = id,
        revision = revision,
        isEdited = current.isEdited
    )
}

@Composable
internal fun Asset.currentThumbnailSource(): ThumbnailSource {
    val edit = LocalThumbnailEnvironment.current?.edits?.get(id)
    return remember(this, edit) { thumbnailSource(edit) }
}

@Composable
internal fun albumCoverSource(url: String, id: String?): ThumbnailSource {
    val revision = if (id == null) null else LocalThumbnailEnvironment.current?.edits?.get(id)?.image
    return ThumbnailSource(
        url = url.withImageRevision(revision),
        identity = url.withImageRevision(revision),
        assetId = id,
        revision = revision
    )
}

@Composable
internal fun photoTransitionKey(id: String): String {
    val revision = LocalThumbnailEnvironment.current?.edits?.get(id)?.image
    return if (revision == null) "thumb_$id" else "thumb_$id|${revision.revision}"
}

internal data class ThumbnailVariant(
    val url: String,
    val rendition: ThumbnailRendition,
    val diskKey: String,
    val size: IntSize,
    val scale: Scale
) {
    val memoryKey: String get() = "$diskKey|decode=${size.width}x${size.height}|$scale"

    fun covers(requested: ThumbnailVariant, source: ThumbnailSource, sizes: ThumbnailSizes): Boolean =
        diskKey == source.diskKey(rendition, sizes) &&
            (rendition == requested.rendition || rendition == ThumbnailRendition.PREVIEW) &&
            size.width >= requested.size.width && size.height >= requested.size.height
}

internal suspend fun ImageLoader.executeThumbnailVariant(
    context: PlatformContext,
    source: ThumbnailSource,
    variant: ThumbnailVariant,
    refresh: Boolean = false
): DisplayedThumbnail? {
    val request = ImageRequest.Builder(context)
        .data(variant.url)
        .diskCacheKey(variant.diskKey)
        .memoryCacheKey(variant.memoryKey)
        .size(variant.size.width, variant.size.height)
        .maxBitmapSize(Size(variant.size.width, variant.size.height))
        .scale(variant.scale)
        .precision(Precision.INEXACT)
        .apply {
            if (refresh) {
                memoryCachePolicy(CachePolicy.WRITE_ONLY)
                diskCachePolicy(CachePolicy.WRITE_ONLY)
                httpHeaders(NetworkHeaders.Builder().set("Cache-Control", "no-cache").build())
            }
            if (variant.rendition != ThumbnailRendition.SINGLE) {
                fetcherFactory(GeneratedThumbnailFetcher)
            }
        }
        .build()
    val result = execute(request)
    val success = when {
        result is SuccessResult && result.hasPixels() -> result
        source.aspectRatio == null &&
            (result is SuccessResult || result is ErrorResult && result.throwable.isSkiaEmptyBitmapFailure()) ->
            recoverEmptyThumbnail(request, variant.diskKey)
        else -> null
    }
    currentCoroutineContext().ensureActive()
    return success?.takeIf { it.hasPixels() }?.let {
        DisplayedThumbnail(variant, it.memoryCacheKey, it.image)
    }
}

private fun SuccessResult.hasPixels() = image.width > 0 && image.height > 0

// Skiko JVM and Native can reject construction of a Canvas for an empty Skia bitmap.
private fun Throwable.isSkiaEmptyBitmapFailure() =
    this is RuntimeException && message == "Can't wrap nullptr"

private suspend fun ImageLoader.recoverEmptyThumbnail(
    request: ImageRequest,
    diskKey: String
): SuccessResult? = withContext(Dispatchers.IO) {
    val cache = diskCache ?: return@withContext null
    runSuspendCatching {
        cache.openSnapshot(diskKey)?.use { snapshot ->
            val code = cache.responseCode(snapshot)
            if (code != null && code !in 200..299) return@use null

            // Filling 1×1 scales the short axis to one pixel in either orientation.
            // The independent maximum caps the long axis, and we reuse the pinned file.
            val result = execute(
                request.newBuilder()
                    .data(snapshot.data)
                    .fileSystem(cache.fileSystem)
                    .size(1)
                    .maxBitmapSize(Size(MAX_DECODE_EDGE, MAX_DECODE_EDGE))
                    .scale(Scale.FILL)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.WRITE_ONLY)
                    .build()
            ) as? SuccessResult
            result?.takeIf {
                val width = it.image.width
                val height = it.image.height
                width in 1..MAX_DECODE_EDGE && height in 1..MAX_DECODE_EDGE &&
                    width.toLong() * height <= MAX_DECODE_PIXELS
            }
        }
    }.getOrNull()
}

private val GeneratedThumbnailFetcher = Fetcher.Factory<Uri> { data, options, loader ->
    if (data.scheme != "https" && data.scheme != "http") return@Factory null
    val fetcher = loader.components.newFetcher(data, options, loader)?.first
        ?: return@Factory null
    Fetcher {
        try {
            fetcher.fetch()
        } catch (error: HttpException) {
            val code = error.response.code
            if (code == 404 || code == 410) {
                val cache = loader.diskCache
                val key = options.diskCacheKey
                if (cache != null && key != null) {
                    // Coil runs fetchers on its I/O dispatcher. Its disk cache marks a removed
                    // pinned entry for deletion at close, so a successful replacement cannot
                    // enter between checking the cached response and removing it.
                    runSuspendCatching {
                        cache.openSnapshot(key)?.use { snapshot ->
                            if (cache.responseCode(snapshot) == code) cache.remove(key)
                        }
                    }
                }
            }
            throw error
        }
    }
}

@OptIn(InternalCoilApi::class)
private fun DiskCache.responseCode(snapshot: DiskCache.Snapshot): Int? =
    if (fileSystem.metadata(snapshot.metadata).size == 0L) null
    else fileSystem.read(snapshot.metadata) { CacheNetworkResponse.readFrom(this).code }

internal data class ThumbnailEnvironment(
    val ownerEpoch: Long?,
    val loader: ImageLoader?,
    val sizes: ThumbnailSizes = ThumbnailSizes(),
    val edits: Map<String, AssetEditState> = emptyMap()
)

internal val LocalThumbnailEnvironment = compositionLocalOf<ThumbnailEnvironment?> { null }

@Composable
internal fun thumbnailEnvironment(): ThumbnailEnvironment =
    LocalThumbnailEnvironment.current ?: ThumbnailEnvironment(
        ownerEpoch = null,
        loader = SingletonImageLoader.get(LocalPlatformContext.current)
    )

internal data class DisplayedThumbnail(
    val variant: ThumbnailVariant,
    val key: MemoryCache.Key?,
    val image: CoilImage
)

internal class ThumbnailPresentation(private val loader: ImageLoader?) {
    private data class Entry(
        val source: ThumbnailSource,
        val variant: ThumbnailVariant,
        val key: MemoryCache.Key
    )

    private val grid = LinkedHashMap<String, Entry>()

    private var transition by mutableStateOf<Pair<ThumbnailSource, DisplayedThumbnail>?>(null)
    private var returningAssetId: String? = null

    fun publish(source: ThumbnailSource, displayed: DisplayedThumbnail) {
        val id = source.assetId ?: return
        val key = displayed.key ?: return
        grid.remove(id)
        grid[id] = Entry(source, displayed.variant, key)
        if (grid.size > GRID_CACHE_LIMIT) grid.remove(grid.keys.first())
    }

    fun cached(source: ThumbnailSource): DisplayedThumbnail? =
        source.assetId?.let(grid::get)?.takeIf { it.source == source }?.let(::resolve)

    fun capture(source: ThumbnailSource, displayed: DisplayedThumbnail?) {
        transition = (displayed ?: cached(source))?.let { source to it }
    }

    fun captureReturn(assetId: String?) {
        returningAssetId = assetId
        val entry = assetId?.let(grid::get)
        transition = entry?.let { record -> resolve(record)?.let { record.source to it } }
    }

    fun endTransition() {
        returningAssetId = null
        transition = null
    }

    fun presented(source: ThumbnailSource): DisplayedThumbnail? =
        transition?.takeIf { it.first == source }?.second ?: cached(source)

    fun remount(source: ThumbnailSource, sizes: ThumbnailSizes): DisplayedThumbnail? =
        presented(source) ?: source.assetId?.takeIf { it == returningAssetId }?.let {
            source.viewerFallback(sizes)?.let { variant -> variant.cachedIn(loader) }
        }

    private fun resolve(entry: Entry): DisplayedThumbnail? = entry.variant.cachedIn(loader, entry.key)
}

internal fun ThumbnailVariant.cachedIn(
    loader: ImageLoader?,
    key: MemoryCache.Key = MemoryCache.Key(memoryKey)
): DisplayedThumbnail? =
    loader?.memoryCache?.get(key)?.image?.let { DisplayedThumbnail(this, key, it) }

internal val LocalThumbnailPresentation = compositionLocalOf<ThumbnailPresentation?> { null }

internal class AdaptiveThumbnailState(initial: DisplayedThumbnail?) {
    var displayed by mutableStateOf(initial)
}

@Composable
internal fun rememberGridThumbnail(source: ThumbnailSource): AdaptiveThumbnailState {
    val environment = thumbnailEnvironment()
    val presentation = LocalThumbnailPresentation.current
    val canLoad = LocalAppActive.current && environment.loader != null
    return remember(source, environment.ownerEpoch, environment.loader, presentation) {
        // An unfocused remount starts empty. Only a still-mounted cell keeps its accepted image.
        AdaptiveThumbnailState(if (canLoad) presentation?.remount(source, environment.sizes) else null)
    }
}

@OptIn(FlowPreview::class)
@Composable
internal fun AdaptiveThumbnail(
    source: ThumbnailSource,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    gridState: AdaptiveThumbnailState? = null,
    viewerFallback: Boolean = false
) {
    val environment = thumbnailEnvironment()
    val loader = environment.loader
    val presentation = LocalThumbnailPresentation.current
    val context = LocalPlatformContext.current
    val canDraw = canDrawGalleryImages
    val state = gridState ?: remember(source, environment.ownerEpoch, loader, canDraw) {
        AdaptiveThumbnailState(null)
    }
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val target = if (viewerFallback) ViewerThumbnailFallbackSize else measured
    val crop = contentScale == ContentScale.Crop
    val sizes = environment.sizes
    val hasSource = loader != null && source.url.isNotBlank()
    val request = if (canDraw && LocalAppActive.current && hasSource) {
        if (viewerFallback) source.viewerFallback(sizes) else source.select(target, crop, sizes)
    } else null
    val displayed = state.displayed
    val refreshRequest = if (source.revision != null) LocalCropTools.current?.refreshRequest ?: 0 else 0
    var lastRefresh by remember(state) { mutableIntStateOf(refreshRequest) }
    LaunchedEffect(loader, source, request, state, refreshRequest) {
        if (loader == null || request == null) return@LaunchedEffect
        val refresh = refreshRequest != lastRefresh
        if (!refresh && displayed?.variant?.covers(request, source, sizes) == true) return@LaunchedEffect
        if (!refresh && displayed != null) snapshotFlow { measured }.debounce(UPGRADE_SETTLE_MS).first()

        val loaded = loader.executeThumbnailVariant(context, source, request, refresh)
            ?: if (displayed == null && request.rendition == ThumbnailRendition.PREVIEW) {
                source.select(measured, crop, sizes, thumbnailOnly = true)?.let {
                    loader.executeThumbnailVariant(context, source, it, refresh)
                }
            } else null
        lastRefresh = refreshRequest
        if (loaded != null) {
            ensureActive()
            state.displayed = loaded
            if (gridState != null) presentation?.publish(source, loaded)
        }
    }

    val measure = if (viewerFallback) Modifier else Modifier.onSizeChanged { measured = it }
    Box(modifier.then(measure)) {
        val provisional = source.revision?.takeIf { it.needsRefresh }
        val preview = if (canDraw && hasSource && displayed == null && source.revision != null) {
            LocalCropTools.current?.previewFor(source.revision)
        } else null
        if (preview != null) {
            CroppedPreview(preview, Modifier.matchParentSize(), contentScale, contentDescription)
        } else if (canDraw && hasSource && provisional != null) {
            ProvisionalThumbnail(provisional, allowRefresh = !viewerFallback && source.aspectRatio == null && gridState == null)
        } else if (canDraw && hasSource && displayed != null) {
            ThumbnailBitmap(displayed.image, contentDescription, contentScale, Modifier.matchParentSize())
        }
    }
}

@Composable
internal fun ThumbnailBitmap(
    image: CoilImage,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier
) {
    val context = LocalPlatformContext.current
    Image(
        painter = remember(image, context) { image.asPainter(context) },
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier
    )
}
