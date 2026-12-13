package com.udnahc.immichgallery.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.dao.CachedEditGeometry
import com.udnahc.immichgallery.data.local.dao.SQLITE_IN_QUERY_CHUNK_SIZE
import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.data.model.orientedDimensions
import com.udnahc.immichgallery.data.model.toRequest
import com.udnahc.immichgallery.data.model.validatedEdits
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.model.AssetDetail
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.AssetStackAccessException
import com.udnahc.immichgallery.domain.model.AssetStackLookup
import com.udnahc.immichgallery.domain.model.CropChange
import com.udnahc.immichgallery.domain.model.CropEditorData
import com.udnahc.immichgallery.domain.model.CropEdits
import com.udnahc.immichgallery.domain.model.CropPermissions
import com.udnahc.immichgallery.domain.model.CropSaveResult
import com.udnahc.immichgallery.domain.model.CropUnavailable
import com.udnahc.immichgallery.domain.model.CropUnavailableException
import com.udnahc.immichgallery.domain.model.SavedCropGeometry
import com.udnahc.immichgallery.domain.model.allowsCrop
import com.udnahc.immichgallery.domain.model.toDetail
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.runSuspendCatching
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

class AssetRepository(
    private val apiService: ImmichApiService,
    private val database: AppDatabase,
    private val serverConfigRepository: ServerConfigRepository,
    private val sessionStateRepository: SessionStateRepository
) {
    suspend fun getAssetDetail(assetId: String): AssetDetail =
        sessionStateRepository.withOperation {
            val baseUrl = serverConfigRepository.currentSession().serverUrl.trimEnd('/')
            val response = apiService.getAssetInfo(assetId)
            response.toDetail(baseUrl)
        }

    suspend fun getAssetStack(assetId: String): AssetStackLookup =
        sessionStateRepository.withOperation {
            val baseUrl = serverConfigRepository.currentSession().serverUrl.trimEnd('/')
            val asset = try {
                apiService.getAssetInfo(assetId)
            } catch (error: Throwable) {
                throw error.asStackAccessException()
            }
            val stackId = asset.stack?.id ?: return@withOperation AssetStackLookup.NoStack
            val stack = try {
                apiService.getStack(stackId).toDomain(baseUrl)
            } catch (error: Throwable) {
                throw error.asStackAccessException()
            }
            if (stack.assets.isEmpty()) {
                AssetStackLookup.NoSupportedMembers
            } else {
                AssetStackLookup.Available(stack)
            }
        }

    private val permissionsLock = Mutex()
    private var permissionLookup: Pair<SessionOperationStamp, CropPermissions?>? = null
    private val saveLock = Mutex()

    // The singleton is the sole revision writer. Restore before the first
    // emission, and publish only after the writer transaction has committed.
    private val editStates = MutableStateFlow<Map<String, AssetEditState>?>(null)

    internal suspend fun cropPermissions(
        ownerEpoch: Long,
        isOnline: StateFlow<Boolean>? = null
    ): CropPermissions? =
        sessionStateRepository.withOperationForOwner(ownerEpoch) { token ->
            val stamp = SessionOperationStamp(token.generation, token.ownerEpoch)
            if (isOnline == null) return@withOperationForOwner readCropPermissions(stamp).getOrNull()

            // The first value starts the lookup. Keep observing during each read
            // and retain at most one recovery for a transient failure.
            isOnline.withIndex()
                .filter { (index, online) -> index == 0 || online }
                .conflate()
                .map { readCropPermissions(stamp) }
                .first { it.isSuccess }
                .getOrNull()
        }

    private suspend fun readCropPermissions(stamp: SessionOperationStamp): Result<CropPermissions?> =
        permissionsLock.withLock {
            permissionLookup?.takeIf { it.first == stamp }?.let { return@withLock Result.success(it.second) }
            val lookup = runSuspendCatching {
                val grants = apiService.getKeyPermissions()
                if (!grants.allowsCrop()) return@runSuspendCatching null
                val ownerId = apiService.getMyUser().id
                require(ownerId.isNotBlank())
                CropPermissions(stamp, ownerId, "all" in grants || "asset.edit.delete" in grants)
            }
            val status = (lookup.exceptionOrNull() as? ClientRequestException)?.response?.status
            if (lookup.isFailure && status != HttpStatusCode.Unauthorized && status != HttpStatusCode.Forbidden) {
                return@withLock lookup
            }
            currentCoroutineContext().ensureActive()
            val permissions = lookup.getOrNull()
            permissionLookup = stamp to permissions
            Result.success(permissions)
        }

    internal fun observeAssetEdits(ownerEpoch: Long): Flow<Map<String, AssetEditState>> = channelFlow {
        while (true) {
            currentCoroutineContext().ensureActive()
            val stamp = sessionStateRepository.awaitAdmittedStamp()
            if (stamp.ownerEpoch != ownerEpoch) return@channelFlow
            try {
                // Only the child is registered for cancellation. A failed
                // logout readmits the retained screen under a new generation.
                coroutineScope {
                    sessionStateRepository.withOperationForStamp(stamp) { token ->
                        sessionStateRepository.withCommit(token) { restoreEdits(stamp) }
                        val cached = database.assetDao().observeCachedEditGeometry().distinctUntilChanged()
                        editStates.filterNotNull().combine(cached) { states, rows ->
                            retainCachedGeometry(token, states, rows)
                        }.distinctUntilChanged().collect { send(it) }
                    }
                }
                return@channelFlow
            } catch (_: StaleSessionOperationException) {
                // Wait for the mutation result before deciding whether to resume.
            } catch (_: SessionOperationRejectedException) {
                // Admission closed between the snapshot and registration.
            }
        }
    }

    private suspend fun retainCachedGeometry(
        token: SessionOperationToken,
        states: Map<String, AssetEditState>,
        rows: List<CachedEditGeometry>
    ): Map<String, AssetEditState> {
        val changed = rows.filter { row ->
            val state = states[row.assetId] ?: return@filter false
            val geometry = state.geometry
            state.image.revision == row.revision &&
                (geometry == null || geometry.aspectRatio != row.aspectRatio || geometry.isEdited != row.isEdited)
        }
        if (changed.isEmpty()) return editStates.value.orEmpty()
        // Different screens can receive Room snapshots out of order. Confirm
        // changed rows under the writer guard before retaining them after pruning.
        return sessionStateRepository.withCommit(token) {
            val current = editStates.value.orEmpty()
            val ids = changed.mapNotNull { row ->
                row.assetId.takeIf { current[it]?.image?.revision == row.revision }
            }
            if (ids.isEmpty()) return@withCommit current
            val updated = current.toMutableMap()
            withContext(Dispatchers.IO) {
                for (chunk in ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)) {
                    for (asset in database.assetDao().getAssetsByIds(chunk)) {
                        // A detail sync may have replaced the observed row with a provisional aspect.
                        if (asset.isEdited && !asset.editsResolved) continue
                        val state = current.getValue(asset.id)
                        val geometry = SavedCropGeometry(asset.aspectRatio, asset.isEdited, emptyList())
                        updated[asset.id] = state.copy(geometry = geometry)
                    }
                }
            }
            editStates.value = updated
            updated
        }
    }

    private suspend fun restoreEdits(stamp: SessionOperationStamp) {
        val current = editStates.value
        if (current != null && (current.isEmpty() || current.values.first().image.session == stamp)) return
        editStates.value = database.assetDao().getEditRevisions().associate { row ->
            val image = AssetEditRevision(row.assetId, row.revision, row.needsRefresh, stamp)
            row.assetId to AssetEditState(image, current?.get(row.assetId)?.takeIf {
                it.image.revision == row.revision && it.image.session.ownerEpoch == stamp.ownerEpoch
            }?.geometry)
        }
    }

    internal suspend fun getCropEditorData(
        assetId: String,
        permissions: CropPermissions
    ): Result<CropEditorData> = sessionStateRepository.withOperationForStamp(permissions.session) {
        runSuspendCatching { readEditor(assetId, permissions) }.recoverCatching { error ->
            when (error) {
                is CropUnavailableException -> throw error
                is ClientRequestException -> throw CropUnavailableException(CropUnavailable.ACCESS)
                is IllegalArgumentException -> throw CropUnavailableException(CropUnavailable.UNSUPPORTED_EDITS)
                else -> throw CropUnavailableException(CropUnavailable.LOAD_FAILED)
            }
        }
    }

    private suspend fun readEditor(assetId: String, permissions: CropPermissions): CropEditorData {
        if (assetId.isBlank() || !assetId.all { it.isLetterOrDigit() || it == '-' || it == '_' } ||
            cropPermissions(permissions.session.ownerEpoch) != permissions
        ) throw CropUnavailableException(CropUnavailable.ACCESS)

        val revision = database.assetDao().getEditRevision(assetId)?.revision
        val asset = apiService.getCropAssetInfo(assetId)
        if (asset.id != assetId) throw CropUnavailableException(CropUnavailable.SOURCE_CHANGED)
        if (asset.ownerId != permissions.ownerId) throw CropUnavailableException(CropUnavailable.WRONG_OWNER)
        val mime = asset.originalMimeType.orEmpty().lowercase()
        val extension = asset.originalFileName.substringAfterLast('.', "").lowercase()
        if (asset.type != "IMAGE" || asset.livePhotoVideoId != null ||
            asset.exifInfo?.projectionType.equals("EQUIRECTANGULAR", ignoreCase = true) ||
            extension.isBlank() || extension in setOf("insp", "gif", "svg") ||
            !mime.startsWith("image/") || mime == "image/gif" || mime.startsWith("image/svg")
        ) throw CropUnavailableException(CropUnavailable.UNSUPPORTED_MEDIA)
        val checksum = asset.checksum?.takeIf { it.isNotBlank() }
            ?: throw CropUnavailableException(CropUnavailable.SOURCE_CHANGED)
        val exif = asset.exifInfo ?: throw CropUnavailableException(CropUnavailable.MISSING_DIMENSIONS)
        val (width, height) = exif.orientedDimensions()
            ?: throw CropUnavailableException(CropUnavailable.MISSING_DIMENSIONS)
        val response = apiService.getEditableEdits(assetId)
        val edits = response.validatedEdits(assetId, width, height)
        if (edits.isEdited != asset.isEdited || database.assetDao().getEditRevision(assetId)?.revision != revision) {
            throw CropUnavailableException(CropUnavailable.SOURCE_CHANGED)
        }
        return CropEditorData(
            permissions = permissions,
            assetId = assetId,
            previewUrl = previewUrl(assetId, edited = false),
            width = width,
            height = height,
            orientation = exif.orientation,
            fileName = asset.originalFileName,
            mimeType = mime,
            checksum = checksum,
            edits = edits,
            editIds = response.edits.map { it.id },
            revision = revision,
            thumbhash = asset.thumbhash?.takeIf { it.isNotBlank() }
        )
    }

    private fun previewUrl(assetId: String, edited: Boolean): String {
        val base = serverConfigRepository.currentSession().serverUrl.trimEnd('/')
        return "$base/api/assets/$assetId/thumbnail?size=preview&edited=$edited"
    }

    internal suspend fun saveCrop(editor: CropEditorData, change: CropChange): CropSaveResult {
        val replacement = editor.replacement(change) ?: return CropSaveResult.Invalid
        if (!saveLock.tryLock()) return CropSaveResult.Busy
        try {
            return sessionStateRepository.withOperationForStamp(editor.permissions.session) { token ->
                val fresh = runSuspendCatching { readEditor(editor.assetId, editor.permissions) }
                    .getOrElse { error ->
                        return@withOperationForStamp if (error is CropUnavailableException ||
                            error is IllegalArgumentException
                        ) CropSaveResult.Conflict else CropSaveResult.Failed
                    }
                // An earlier edit's thumbnail can finish while the editor is open.
                if (fresh.copy(thumbhash = editor.thumbhash) != editor) return@withOperationForStamp CropSaveResult.Conflict
                currentCoroutineContext().ensureActive()
                val failure = submitEdits(editor, replacement)
                if (failure != null) return@withOperationForStamp failure

                runSuspendCatching {
                    sessionStateRepository.withCommit(token) {
                        currentCoroutineContext().ensureActive()
                        val state = commitCrop(fresh, replacement)
                        CropSaveResult.Accepted(state)
                    }
                }.getOrElse { CropSaveResult.AcceptedCacheFailed }
            }
        } finally {
            saveLock.unlock()
        }
    }

    // Immich has no compare-and-set. A timeout or an unexpected reply warrants
    // one read of the target state, never another PUT or DELETE.
    private suspend fun submitEdits(editor: CropEditorData, replacement: CropEdits): CropSaveResult? {
        val id = editor.assetId
        try {
            if (replacement.isEdited) {
                val response = apiService.putAssetEdits(id, replacement.toRequest())
                if (response.validatedEdits(id, editor.width, editor.height) == replacement) return null
            } else {
                apiService.deleteAssetEdits(id)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ClientRequestException) {
            return when (error.response.status) {
                HttpStatusCode.Conflict, HttpStatusCode.PreconditionFailed -> CropSaveResult.Conflict
                HttpStatusCode.RequestTimeout -> reconcileEdits(editor, replacement)
                else -> CropSaveResult.Failed
            }
        } catch (_: Exception) {
            // The server may have committed before the connection failed.
        }
        return reconcileEdits(editor, replacement)
    }

    private suspend fun reconcileEdits(editor: CropEditorData, replacement: CropEdits): CropSaveResult? {
        val observed = runSuspendCatching {
            apiService.getEditableEdits(editor.assetId)
                .validatedEdits(editor.assetId, editor.width, editor.height)
        }.getOrNull()
        return when (observed) {
            replacement -> null
            null, editor.edits -> CropSaveResult.UnknownOutcome
            else -> CropSaveResult.Conflict
        }
    }

    private suspend fun commitCrop(editor: CropEditorData, replacement: CropEdits): AssetEditState {
        val stamp = editor.permissions.session
        restoreEdits(stamp)
        val id = editor.assetId
        val aspect = replacement.aspect(editor.width, editor.height)
        val image = AssetEditRevision(id, Uuid.random().toString(), needsRefresh = true, session = stamp)
        val dao = database.assetDao()
        val geometry = database.useWriterConnection { writer ->
            writer.immediateTransaction {
                val existing = dao.getAssetsByIds(listOf(id)).singleOrNull()
                val updated = existing?.copy(
                    aspectRatio = aspect, isEdited = replacement.isEdited, editsResolved = replacement.isEdited
                )
                val changed = updated != null && orderedAssetFingerprintChanged(existing, updated)
                if (updated != null && updated != existing) {
                    dao.upsertAssetsRefreshingTimelineSnapshots(listOf(updated))
                }
                dao.upsertEditRevision(AssetEditRevisionEntity(id, image.revision, image.needsRefresh))
                val buckets = if (changed) dao.getTimelineBucketsForAssetIds(listOf(id)) else emptyList()
                SavedCropGeometry(aspect, replacement.isEdited, buckets)
            }
        }
        val state = AssetEditState(image, geometry, previousThumbhash = editor.thumbhash)
        editStates.value = editStates.value.orEmpty() + (id to state)
        return state
    }

    // Immich queues derivative generation after accepting the write. Avoid
    // caching the previous crop, even for a move with the same aspect ratio.
    private suspend fun loadEditedPreview(state: AssetEditState, reload: suspend (String) -> Boolean): Boolean {
        val image = state.image
        val waits = if (image.needsRefresh) listOf(400L, 900L, 1800L, 3600L) else listOf(0L)
        for ((attempt, wait) in waits.withIndex()) {
            delay(wait)
            if (editStates.value?.get(image.assetId)?.image != image) return false
            // Tiny edits can have identical hashes. On the last attempt rely
            // on the decoded dimensions, as we also do for restored edits.
            if (state.previousThumbhash != null && attempt < waits.lastIndex) {
                val info = runSuspendCatching { apiService.getAssetInfo(image.assetId) }.getOrNull()
                if (info?.thumbhash == state.previousThumbhash) continue
            }
            val url = previewUrl(image.assetId, edited = true) + "&c=" + Uuid.random()
            if (reload(url)) return true
        }
        return false
    }

    internal suspend fun refreshCrop(
        expected: AssetEditRevision,
        reload: suspend (previewUrl: String) -> Boolean
    ): Boolean = sessionStateRepository.withOperationForStamp(expected.session) { token ->
        runSuspendCatching {
            val id = expected.assetId
            val current = sessionStateRepository.withCommit(token) {
                restoreEdits(expected.session)
                editStates.value?.get(id)
            }
            if (current == null || current.image != expected) return@runSuspendCatching false
            if (!loadEditedPreview(current, reload)) return@runSuspendCatching false
            sessionStateRepository.withCommit(token) {
                currentCoroutineContext().ensureActive()
                val latest = editStates.value?.get(id)
                if (latest == null || latest.image != expected) return@withCommit false
                // Pending previews bypass both caches. Keep the save's revision
                // stable for page fetches and editors already using that crop.
                val image = if (expected.needsRefresh) expected.copy(needsRefresh = false)
                    else expected.copy(revision = Uuid.random().toString())
                database.assetDao().upsertEditRevision(AssetEditRevisionEntity(id, image.revision, false))
                editStates.value = editStates.value.orEmpty() + (id to latest.copy(image = image, previousThumbhash = null))
                true
            }
        }.getOrDefault(false)
    }

    internal suspend fun clearCacheForSessionMutation() {
        permissionLookup = null
        editStates.value = null
        withContext(Dispatchers.IO) {
            database.useWriterConnection { writer ->
                writer.immediateTransaction {
                    database.assetDao().clearEditRevisions()
                    database.assetDao().clearAll()
                    database.syncMetadataDao().clearAll()
                }
            }
        }
    }
}

private fun Throwable.asStackAccessException(): AssetStackAccessException {
    if (this is CancellationException) throw this
    return when (this) {
        is AssetStackAccessException -> this
        is ClientRequestException -> when (response.status) {
            HttpStatusCode.Unauthorized,
            HttpStatusCode.Forbidden -> AssetStackAccessException.PermissionDenied(this)
            HttpStatusCode.NotFound,
            HttpStatusCode.MethodNotAllowed,
            HttpStatusCode.NotImplemented -> AssetStackAccessException.Unavailable(this)
            else -> AssetStackAccessException.Transient(this)
        }
        is ResponseException -> AssetStackAccessException.Transient(this)
        else -> AssetStackAccessException.Transient(this)
    }
}
