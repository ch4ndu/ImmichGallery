package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.orientedDimensions
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.model.simulateEditDimensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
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
    constructor(
        apiService: ImmichApiService,
        @Suppress("UNUSED_PARAMETER") assetDao: AssetDao,
        @Suppress("UNUSED_PARAMETER") sessionStateRepository: SessionStateRepository
    ) : this(apiService)

    private val log = logging("AssetEditsEnricher")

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
        return coroutineScope {
            edited.mapNotNull { asset ->
                val (width, height) = asset.exifInfo?.orientedDimensions() ?: return@mapNotNull null
                async(Dispatchers.IO) {
                    semaphore.withPermit { resolveAspect(asset.id, width, height) }
                }
            }.awaitAll()
                .mapNotNull { it }
                .associate { it.assetId to it.aspectRatio }
        }
    }

    private suspend fun resolveAspect(assetId: String, width: Int, height: Int): ResolvedEditAspect? {
        try {
            val editsResp = apiService.getAssetEdits(assetId)
            val finalDims = simulateEditDimensions(
                width, height, editsResp.edits
            ) ?: return null
            val aspect = finalDims[0].toFloat() / finalDims[1].toFloat()
            return ResolvedEditAspect(assetId, aspect)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "Failed to resolve edits for <redacted>" }
            return null
        }
    }

    private data class ResolvedEditAspect(
        val assetId: String,
        val aspectRatio: Float
    )

    companion object {
        private const val EDIT_FETCH_PARALLELISM = 8
    }
}
