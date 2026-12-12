package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.model.AssetEditActionItem
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.orientedDimensions
import com.udnahc.immichgallery.data.model.validatedEdits
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.model.simulateEditDimensions
import com.udnahc.immichgallery.domain.model.toAssetEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.lighthousegames.logging.logging

/**
 * Simulates non-destructive edits on the orientation-normalized, pre-edit EXIF
 * dimensions. Immich may already have applied edits to the top-level dimensions.
 *
 * Bounded parallelism avoids saturating the server on libraries with many
 * edited assets. Individual failures are swallowed; the row keeps its
 * approximate aspect and `editsResolved` stays false so the next sync retries.
 */
class AssetEditsEnricher(
    private val apiService: ImmichApiService
) {
    private val log = logging("AssetEditsEnricher")
    private val resolutionMutex = Mutex()
    private val detailResolutions = linkedMapOf<String, DetailResolution>()

    // Room stores only the exact result. Derivative dimensions can differ from that result.
    internal suspend fun matchesDetailResolution(asset: AssetResponse, aspect: Float): Boolean {
        val previous = resolutionMutex.withLock { detailResolutions[asset.id] }
        if (previous != null) return previous == asset.detailResolution(aspect)
        val width = asset.width?.takeIf { it > 0 } ?: return false
        val height = asset.height?.takeIf { it > 0 } ?: return false
        return width.toFloat() / height == aspect
    }

    internal suspend fun clearDetailResolutions() {
        resolutionMutex.withLock { detailResolutions.clear() }
    }

    /**
     * Resolves edited asset aspects without mutating Room. Detail repositories use
     * this before their writer transaction so relation replacement and Mosaic
     * invalidation describe the final persisted content atomically.
     */
    suspend fun resolve(assets: List<AssetResponse>): Map<String, Float> {
        val edited = assets.filter { it.isEdited }
        if (edited.isEmpty()) return emptyMap()
        log.d { "Enriching aspect for <redacted> edited assets" }
        val semaphore = Semaphore(EDIT_FETCH_PARALLELISM)
        val resolved = coroutineScope {
            edited.mapNotNull { asset ->
                val (width, height) = asset.exifInfo?.orientedDimensions() ?: return@mapNotNull null
                async(Dispatchers.IO) {
                    semaphore.withPermit { resolveAspect(asset.id, width, height) }
                }
            }.awaitAll()
                .mapNotNull { it }
                .associate { it.assetId to it.aspectRatio }
        }
        resolutionMutex.withLock {
            for (asset in edited) {
                val aspect = resolved[asset.id] ?: continue
                val resolution = asset.detailResolution(aspect) ?: continue
                detailResolutions[asset.id] = resolution
                if (detailResolutions.size > MAX_DETAIL_RESOLUTIONS) {
                    detailResolutions.remove(detailResolutions.keys.first())
                }
            }
        }
        return resolved
    }

    // Derivatives can still describe the previous crop. During explicit sync
    // use the authoritative list, including a later removal by another client.
    internal suspend fun resolveLocalEdits(assets: List<AssetResponse>): Map<String, AssetEntity> {
        if (assets.isEmpty()) return emptyMap()
        val permits = Semaphore(EDIT_FETCH_PARALLELISM)
        return coroutineScope {
            assets.map { asset ->
                async(Dispatchers.IO) {
                    permits.withPermit {
                        try {
                            // Search pages can omit EXIF. Only a locally edited
                            // member needs a full source read when that happens.
                            val source = if (asset.exifInfo?.orientedDimensions() != null) asset else {
                                apiService.getAssetInfo(asset.id).also { require(it.id == asset.id) }
                            }
                            resolveLocalEdit(source)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Detail preparation can reuse a matching resolved
                            // row or keep this member unresolved for retry.
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull().associateBy { it.id }
        }
    }

    internal suspend fun resolveLocalEdit(asset: AssetResponse): AssetEntity {
        val (width, height) = checkNotNull(asset.exifInfo?.orientedDimensions())
        val edits = apiService.getEditableEdits(asset.id).validatedEdits(asset.id, width, height)
        return asset.toAssetEntity().copy(
            aspectRatio = edits.aspect(width, height),
            isEdited = edits.isEdited,
            editsResolved = edits.isEdited
        )
    }

    private suspend fun resolveAspect(assetId: String, width: Int, height: Int): ResolvedEditAspect? {
        try {
            val response = apiService.getAssetEdits(assetId)
            check(response.assetId.isEmpty() || response.assetId == assetId)
            return ResolvedEditAspect(assetId, calculateAspect(width, height, response.edits))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "Failed to resolve edits for <redacted>" }
            return null
        }
    }

    internal suspend fun resolveTimelineAspect(asset: AssetResponse): Float {
        val (width, height) = checkNotNull(asset.exifInfo?.orientedDimensions())
        val response = apiService.getAssetEdits(asset.id)
        check(response.assetId.isEmpty() || response.assetId == asset.id) { "Asset edits identity mismatch" }
        val edits = response.edits
        // The shared simulator tolerates unsupported actions for detail grids. Timeline
        // cannot mark geometry exact if the simulator would skip a geometry action.
        check(edits.all { edit ->
            val parameters = edit.parameters
            when (edit.action.uppercase()) {
                "CROP" -> (parameters.width ?: 0) > 0 && (parameters.height ?: 0) > 0
                "ROTATE" -> parameters.angle?.rem(90) == 0
                "MIRROR" -> true
                else -> false
            }
        }) { "Unsupported Timeline edit geometry" }
        return calculateAspect(width, height, edits)
    }

    private fun calculateAspect(width: Int, height: Int, edits: List<AssetEditActionItem>): Float {
        val finalDims = checkNotNull(simulateEditDimensions(width, height, edits)) {
            "Asset edit dimensions could not be calculated"
        }
        val aspect = finalDims[0].toFloat() / finalDims[1].toFloat()
        check(aspect.isFinite() && aspect > 0f) { "Invalid edited asset aspect" }
        return aspect
    }

    private data class ResolvedEditAspect(
        val assetId: String,
        val aspectRatio: Float
    )

    private data class DetailResolution(
        val width: Int?,
        val height: Int?,
        val ratio: Float?,
        val thumbhash: String?,
        val sourceSize: Pair<Int, Int>,
        val checksum: String?,
        val aspect: Float
    )

    private fun AssetResponse.detailResolution(aspect: Float): DetailResolution? {
        val sourceSize = exifInfo?.orientedDimensions() ?: return null
        // Pre-edit EXIF alone cannot distinguish two crops of the same photo.
        val hasSize = (width ?: 0) > 0 && (height ?: 0) > 0
        val hasRatio = ratio != null && ratio.isFinite() && ratio > 0f
        if (!hasSize && !hasRatio && thumbhash.isNullOrBlank()) return null
        return DetailResolution(width, height, ratio, thumbhash, sourceSize, checksum, aspect)
    }

    companion object {
        private const val EDIT_FETCH_PARALLELISM = 8
        private const val MAX_DETAIL_RESOLUTIONS = 1024
    }
}
