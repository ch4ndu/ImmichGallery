package com.udnahc.immichgallery.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.maxBitmapSize
import coil3.size.Scale
import coil3.size.Size
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.AssetType

private const val PREVIEW_EDGE = 1920

internal fun ImageRequest.Builder.uncachedPreview(url: String): ImageRequest.Builder =
    data(url)
        .size(PREVIEW_EDGE, PREVIEW_EDGE)
        .maxBitmapSize(Size(PREVIEW_EDGE, PREVIEW_EDGE))
        .scale(Scale.FIT)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .httpHeaders(NetworkHeaders.Builder().set("Cache-Control", "no-cache, no-store").build())

// Match Immich's cache-busting query for HTTP caches and URL-keyed tile decoders.
internal fun String.withImageRevision(revision: AssetEditRevision?): String =
    if (revision == null || revision.needsRefresh) this
    else this + (if ('?' in this) "&c=" else "?c=") + revision.revision

internal fun ImageRequest.Builder.editedOriginal(url: String, revision: AssetEditRevision?): ImageRequest.Builder {
    if (revision == null) return data(url)
    if (revision.needsRefresh) {
        return uncachedPreview(url.substringBeforeLast("/original") + "/thumbnail?size=preview&edited=true")
    }
    val identity = url.withImageRevision(revision)
    return data(identity).diskCacheKey(identity).memoryCacheKey(identity)
}

internal data class ViewerImagePrefetchTarget(
    val assetId: String,
    val url: String,
    val width: Int,
    val height: Int,
    val revision: AssetEditRevision? = null
) {
    fun imageRequest(context: PlatformContext): ImageRequest = ImageRequest.Builder(context)
        .editedOriginal(url, revision)
        .size(Size(width, height))
        .build()
}

internal fun viewerImagePrefetchAssets(assets: List<Asset>, settledPage: Int, upcoming: Asset?): List<Asset> =
    (listOf(settledPage - 1, settledPage, settledPage + 1).mapNotNull(assets::getOrNull) + listOfNotNull(upcoming)).distinctBy { it.id }

internal fun viewerImagePrefetchTargets(
    assets: List<Asset>,
    settledPage: Int,
    viewportSize: IntSize,
    upcoming: Asset? = null
): List<ViewerImagePrefetchTarget> = viewerImagePrefetchTargets(
    assets = viewerImagePrefetchAssets(assets, settledPage, upcoming),
    viewportSize = viewportSize
)

internal fun viewerImagePrefetchTargets(
    assets: List<Asset>,
    viewportSize: IntSize,
    edits: Map<String, AssetEditState> = emptyMap()
): List<ViewerImagePrefetchTarget> {
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return emptyList()
    return assets.mapNotNull { asset ->
        val revision = edits[asset.id]?.image
        if (asset.type != AssetType.IMAGE || revision?.needsRefresh == true) return@mapNotNull null
        ViewerImagePrefetchTarget(
            assetId = asset.id,
            url = asset.originalUrl,
            width = viewportSize.width,
            height = viewportSize.height,
            revision = revision
        )
    }.distinct()
}

internal fun interface ViewerImagePrefetchHandle {
    fun dispose()
}

internal class ViewerImagePrefetchController(
    private val enqueue: (ViewerImagePrefetchTarget) -> ViewerImagePrefetchHandle
) {
    private val active = linkedMapOf<ViewerImagePrefetchTarget, ViewerImagePrefetchHandle>()

    fun update(targets: List<ViewerImagePrefetchTarget>) {
        val desired = targets.toSet()
        active.keys.filterNot(desired::contains).forEach { target ->
            active.remove(target)?.dispose()
        }
        desired.filterNot(active::containsKey).forEach { target ->
            active[target] = enqueue(target)
        }
    }

    fun dispose() {
        active.values.forEach(ViewerImagePrefetchHandle::dispose)
        active.clear()
    }

    internal fun activeTargetsForTests(): Set<ViewerImagePrefetchTarget> = active.keys
}

@Composable
internal fun ViewerImagePrefetch(
    assets: List<Asset>,
    settledPage: Int,
    upcoming: Asset? = null
) {
    ViewerImagePrefetchCandidates(
        assets = viewerImagePrefetchAssets(assets, settledPage, upcoming)
    )
}

@Composable
internal fun ViewerImagePrefetchCandidates(
    assets: List<Asset>
) {
    if (!LocalAppActive.current) return
    val environment = thumbnailEnvironment()
    val imageLoader = environment.loader ?: return
    val context = LocalPlatformContext.current
    val viewportSize = LocalWindowInfo.current.containerSize
    val controller = remember(context, imageLoader) {
        ViewerImagePrefetchController { target ->
            val disposable = imageLoader.enqueue(target.imageRequest(context))
            ViewerImagePrefetchHandle(disposable::dispose)
        }
    }

    LaunchedEffect(assets, viewportSize, controller, environment.edits) {
        controller.update(viewerImagePrefetchTargets(assets, viewportSize, environment.edits))
    }

    DisposableEffect(controller) {
        onDispose(controller::dispose)
    }
}
