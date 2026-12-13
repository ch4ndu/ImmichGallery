package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.domain.action.asset.SaveAssetCropAction
import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.CropChange
import com.udnahc.immichgallery.domain.model.CropSaveResult
import com.udnahc.immichgallery.domain.model.CropUnavailable
import com.udnahc.immichgallery.domain.model.CropUnavailableException
import com.udnahc.immichgallery.domain.usecase.asset.GetCropEditorDataUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetCropPermissionsUseCase
import com.udnahc.immichgallery.domain.usecase.asset.ObserveAssetEditsUseCase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssetCropRepositoryJvmTest {
    private val json = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    private val source = """{
        "id":"legacy","ownerId":"owner","type":"IMAGE","originalFileName":"legacy.jpg",
        "originalMimeType":"image/jpeg","checksum":"original","thumbhash":"same","isEdited":true,
        "width":100,"height":100,"exifInfo":{"exifImageWidth":400,"exifImageHeight":300,"orientation":"6"}
    }"""
    private val grants = """{"permissions":["asset.read","asset.view","asset.edit.get","asset.edit.create"]}"""
    private val crop = """{"id":"c","action":"crop","parameters":{"x":0,"y":0,"width":100,"height":100}}"""
    private val mirror = """{"id":"m","action":"mirror","parameters":{"axis":"horizontal"}}"""
    private val recrop = CropChange.Select(AssetCrop(20, 0, 100, 100))
    private val moved = crop.replace("\"x\":0", "\"x\":20")

    private fun edits(actions: String) = """{"assetId":"legacy","edits":[$actions]}"""

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun recoveryDuringPermissionLookupRetainsOneRetryUntilTheFailureArrives() = runTest {
        var keyReads = 0
        val failFirst = CompletableDeferred<Unit>()
        val engine = MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                when (request.url.encodedPath) {
                    "/api/api-keys/me" -> {
                        if (++keyReads == 1) failFirst.await()
                        if (keyReads == 3) respond(grants, headers = json)
                        else respond("", HttpStatusCode.ServiceUnavailable)
                    }
                    "/api/users/me" -> respond("""{"id":"owner"}""", headers = json)
                    else -> error("Unexpected request")
                }
            }
        })
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val access = graph.get<GetCropPermissionsUseCase>()
            val session = graph.get<SessionStateRepository>()
            val online = MutableStateFlow(true)
            val pending = async { access.awaitPermissions(0, online) }
            runCurrent()
            assertEquals(1, keyReads)
            repeat(2) {
                online.value = false
                runCurrent()
                online.value = true
                runCurrent()
            }
            assertEquals(1, keyReads)
            failFirst.complete(Unit)
            runCurrent()
            assertEquals(2, keyReads)
            assertFalse(pending.isCompleted)

            online.value = false
            runCurrent()
            online.value = true
            val granted = assertNotNull(pending.await())
            assertEquals("owner", granted.ownerId)
            assertEquals(granted, access(0))
            assertEquals(3, keyReads)

            session.mutate { }
            val obsolete = async { access.awaitPermissions(1, online) }
            runCurrent()
            assertEquals(4, keyReads)
            session.mutate { }
            online.value = false
            runCurrent()
            online.value = true
            assertFailsWith<StaleSessionOperationException> { obsolete.await() }
            assertFailsWith<StaleSessionOperationException> { access(1) }
            assertEquals(4, keyReads)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun forbiddenPermissionCheckIsTerminalEvenWithAPendingRecovery() = runTest {
        val started = CompletableDeferred<Unit>()
        val deny = CompletableDeferred<Unit>()
        val engine = MockEngine {
            started.complete(Unit)
            deny.await()
            respond("", HttpStatusCode.Forbidden)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val access = fixture.graph.koin.get<GetCropPermissionsUseCase>()
            val online = MutableStateFlow(false)
            val pending = async { access.awaitPermissions(0, online) }
            started.await()
            online.value = true
            runCurrent()
            deny.complete(Unit)
            assertNull(pending.await())
            assertNull(access.awaitPermissions(0, online))
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test
    fun readOnlyAndIneligibleSourcesCannotWriteOrBypassRemoval() = runTest {
        var permissions = """{"permissions":["asset.read"]}"""
        var asset = source
        var actions = crop
        var keyReads = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> {
                    keyReads++
                    permissions
                }
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/legacy" -> asset
                "/api/assets/legacy/edits" -> edits(actions)
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val access = graph.get<GetCropPermissionsUseCase>()
            assertNull(access(0))
            assertNull(access(0))
            assertEquals(1, keyReads)
            graph.get<SessionStateRepository>().mutate { permissions = grants }
            val allowed = assertNotNull(access(1))
            val load = graph.get<GetCropEditorDataUseCase>()
            for ((invalid, reason) in listOf(
                source.replace(":\"owner\"", ":\"other\"") to CropUnavailable.WRONG_OWNER,
                source.replace("IMAGE", "VIDEO") to CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("legacy.jpg", "legacy.INSP") to CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("image/jpeg", "image/gif") to CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("legacy.jpg", "legacy.svg") to CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("\"width\":100", "\"livePhotoVideoId\":\"v\"") to CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("\"orientation\":\"6\"", "\"projectionType\":\"EQUIRECTANGULAR\"") to
                    CropUnavailable.UNSUPPORTED_MEDIA,
                source.replace("400", "0") to CropUnavailable.MISSING_DIMENSIONS
            )) {
                asset = invalid
                assertEquals(reason, assertIs<CropUnavailableException>(load("legacy", allowed).exceptionOrNull()).reason)
            }
            asset = source
            val editor = load("legacy", allowed).getOrThrow()
            assertEquals(300 to 400, editor.width to editor.height)
            assertEquals("https://immich.example/api/assets/legacy/thumbnail?size=preview&edited=false", editor.previewUrl)
            assertFalse(editor.canRemove)
            val save = graph.get<SaveAssetCropAction>()
            assertEquals(CropSaveResult.Invalid, save(editor, CropChange.Remove))
            assertEquals(CropSaveResult.Invalid, save(editor, CropChange.Select(editor.fullFrame)))
            assertEquals(CropSaveResult.Invalid, save(editor, CropChange.Select(editor.initialSelection)))
            asset = source.replace("original\"", "replaced\"")
            assertEquals(CropSaveResult.Conflict, save(editor, recrop))
            asset = source
            actions = "$crop,$mirror"
            assertEquals(CropSaveResult.Conflict, save(editor, recrop))
            val withMirror = load("legacy", allowed).getOrThrow()
            assertTrue(withMirror.canRemove)
            val remaining = assertNotNull(withMirror.replacement(CropChange.Remove))
            assertNull(remaining.crop)
            assertEquals(withMirror.edits.transforms, remaining.transforms)
            assertEquals(2, keyReads)
            assertTrue(engine.requestHistory.all { it.method == HttpMethod.Get })
        }
    }

    @Test
    fun deniedEditsDoNotBlockAlbumOrPersonRefresh() = runTest {
        val uncached = source.replace("legacy", "uncached")
        val other = """{"id":"other","type":"IMAGE","originalFileName":"other.jpg"}"""
        var denyEdits = false
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> grants
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/uncached" -> uncached
                "/api/assets/uncached/edits" -> {
                    if (denyEdits) return@MockEngine respond("denied", HttpStatusCode.Forbidden)
                    val actions = if (request.method == HttpMethod.Put) {
                        crop.replace("\"width\":100", "\"width\":200")
                    } else crop
                    edits(actions).replace("legacy", "uncached")
                }
                "/api/albums/cached-album" -> """{"id":"cached-album","albumName":"Album","assetCount":3}"""
                "/api/search/metadata" -> """{"assets":{"items":[$source,$uncached,$other]}}"""
                "/api/assets/legacy/edits" -> return@MockEngine respond("denied", HttpStatusCode.Forbidden)
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val database = fixture.database
            val dao = database.assetDao()
            dao.upsertEditRevision(AssetEditRevisionEntity("legacy", "saved-legacy", true))
            val cached = dao.getAssetsByIds(listOf("legacy")).single()
            dao.upsertAssetsRefreshingTimelineSnapshots(
                listOf(cached.copy(createdAt = "", isEdited = true, editsResolved = true, aspectRatio = 2f))
            )
            val allowed = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val editor = graph.get<GetCropEditorDataUseCase>()("uncached", allowed).getOrThrow()
            val save = graph.get<SaveAssetCropAction>()
            val saved = assertIs<CropSaveResult.Accepted>(
                save(editor, CropChange.Select(AssetCrop(0, 0, 200, 100)))
            ).state
            assertEquals(2f, saved.geometry?.aspectRatio)
            assertTrue(dao.getAssetsByIds(listOf("uncached")).isEmpty())

            denyEdits = true
            val beforeSync = engine.requestHistory.size
            assertTrue(graph.get<AlbumRepository>().syncAlbumAssetsPage("cached-album", 1).getOrThrow().changed)
            assertTrue(graph.get<PeopleRepository>().syncPersonAssetsPage("cached-person", 1).getOrThrow().changed)
            for (members in listOf(
                database.albumDao().getAlbumAssets("cached-album"),
                database.personDao().getPersonAssets("cached-person")
            )) {
                val byId = members.associateBy { it.id }
                assertEquals(setOf("legacy", "uncached", "other"), byId.keys)
                assertEquals(2f, byId.getValue("legacy").aspectRatio)
                assertTrue(byId.getValue("legacy").editsResolved)
                assertEquals(1f, byId.getValue("uncached").aspectRatio)
                assertTrue(byId.getValue("uncached").isEdited)
                assertFalse(byId.getValue("uncached").editsResolved)
            }
            val lookups = engine.requestHistory.drop(beforeSync).filter { it.url.encodedPath.endsWith("/edits") }
            assertEquals(4, lookups.size)
            assertTrue(lookups.all { it.method == HttpMethod.Get })

            assertEquals(listOf("legacy"), dao.observeCachedEditGeometry().first().map { it.assetId })
            val observe = graph.get<ObserveAssetEditsUseCase>()
            assertEquals(saved, observe(0).first().getValue("uncached"))
            database.albumDao().clearAlbumRefs("cached-album")
            database.personDao().clearPersonRefs("cached-person")
            dao.pruneRemovedAssetCandidates(listOf("uncached"))
            assertTrue(dao.getAssetsByIds(listOf("uncached")).isEmpty())
            assertEquals(saved, observe(0).first().getValue("uncached"))
            assertTrue(save.refresh(saved.image) { true })
            assertEquals(saved.geometry, observe(0).first().getValue("uncached").geometry)
        }
    }

    @Test
    fun sameAspectMoveWaitsForNewThumbhashAndRetriesOnlyThePreview() = runTest {
        var writes = 0
        var checks = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> grants
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/legacy" -> if (writes > 0 && ++checks >= 2) source.replace("same", "new") else source
                "/api/assets/legacy/edits" -> {
                    if (request.method == HttpMethod.Put) writes++
                    edits(if (writes == 0) crop else moved)
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val access = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val editor = graph.get<GetCropEditorDataUseCase>()("legacy", access).getOrThrow()
            val save = graph.get<SaveAssetCropAction>()
            val image = assertIs<CropSaveResult.Accepted>(save(editor, recrop)).state.image
            val urls = mutableListOf<String>()
            assertTrue(save.refresh(image) { url ->
                assertTrue(checks >= 2)
                urls.add(url)
                urls.size == 2
            })
            assertEquals(2, urls.distinct().size)
            assertEquals(1, writes)
            val row = assertNotNull(fixture.database.assetDao().getEditRevision("legacy"))
            assertEquals(image.revision, row.revision)
            assertFalse(row.needsRefresh)
        }
    }

    @Test
    fun saveWinsAgainstOlderAlbumPageAndSameAspectRecropKeepsSnapshots() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var actions = ""
        var newActions = moved
        val unedited = source.replace("\"isEdited\":true", "\"isEdited\":false")
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> grants
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/legacy" -> if (actions.isEmpty()) unedited else source
                "/api/assets/legacy/edits" -> {
                    if (request.method == HttpMethod.Put) actions = newActions
                    edits(actions)
                }
                "/api/albums/cached-album" -> """{"id":"cached-album","albumName":"Album","assetCount":1}"""
                "/api/search/metadata" -> {
                    val page = if (actions.isEmpty()) unedited else source
                    started.complete(Unit)
                    release.await()
                    """{"assets":{"items":[$page]}}"""
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val database = fixture.database
            val dao = database.assetDao()
            val album = graph.get<AlbumRepository>()
            val allowed = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val load = graph.get<GetCropEditorDataUseCase>()
            val save = graph.get<SaveAssetCropAction>()
            val editor = load("legacy", allowed).getOrThrow()
            val stale = async { album.syncAlbumAssetsPage("cached-album", 1) }
            started.await()
            val first = try {
                assertIs<CropSaveResult.Accepted>(save(editor, recrop)).state
            } finally {
                release.complete(Unit)
            }
            assertTrue(stale.await().isFailure)
            assertTrue(dao.getAssetsByIds(listOf("legacy")).single().editsResolved)
            val before = database.timelineDao().getAllBucketSnapshots().associateBy { it.timeBucket }
            assertEquals(setOf("2026-01", "2026-03"), before.keys)
            newActions = crop
            val same = assertIs<CropSaveResult.Accepted>(
                save(load("legacy", allowed).getOrThrow(), CropChange.Select(AssetCrop(0, 0, 100, 100)))
            ).state
            assertNotEquals(first.image.revision, same.image.revision)
            assertTrue(assertNotNull(same.geometry).changedTimelineBuckets.isEmpty())
            assertEquals(before, database.timelineDao().getAllBucketSnapshots().associateBy { it.timeBucket })

            newActions = crop.replace("\"width\":100", "\"width\":200")
            val changed = assertIs<CropSaveResult.Accepted>(
                save(load("legacy", allowed).getOrThrow(), CropChange.Select(AssetCrop(0, 0, 200, 100)))
            ).state
            assertEquals(before.keys, assertNotNull(changed.geometry).changedTimelineBuckets.toSet())
            for (row in database.timelineDao().getAllBucketSnapshots()) {
                assertNotEquals(before.getValue(row.timeBucket).fingerprintHash, row.fingerprintHash)
                assertEquals(2f, dao.getTimelineAssets(row.timeBucket).single().aspectRatio)
            }
            actions = crop
            assertTrue(album.syncAlbumAssetsPage("cached-album", 1).getOrThrow().changed)
            assertEquals(1f, dao.getTimelineAssets("2026-01").single().aspectRatio)
            val observe = graph.get<ObserveAssetEditsUseCase>()
            val observed = observe(0).first().getValue("legacy")
            assertEquals(1f, observed.geometry?.aspectRatio)
            database.timelineDao().clearAllTimelineRefs()
            database.albumDao().clearAlbumRefs("cached-album")
            database.personDao().clearPersonRefs("cached-person")
            dao.pruneRemovedAssetCandidates(listOf("legacy"))
            assertTrue(dao.getAssetsByIds(listOf("legacy")).isEmpty())
            assertEquals(observed, observe(0).first().getValue("legacy"))
            assertTrue(save.refresh(observed.image) { true })
            val refreshed = observe(0).first().getValue("legacy")
            assertEquals(observed.image.copy(needsRefresh = false), refreshed.image)
            assertEquals(observed.geometry, refreshed.geometry)

            actions = ""
            assertTrue(album.syncAlbumAssetsPage("cached-album", 1).getOrThrow().changed)
            val removed = assertNotNull(observe(0).first().getValue("legacy").geometry)
            assertFalse(removed.isEdited)
            assertEquals(0.75f, removed.aspectRatio)
        }
    }

    @Test
    fun retainedObserverResumesAfterFailedLogoutAndStopsOnOwnerReplacement() = runTest {
        var actions = crop
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> grants
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/live" -> source.replace("legacy", "live")
                "/api/assets/live/edits" -> {
                    if (request.method == HttpMethod.Put) actions = moved
                    edits(actions).replace("legacy", "live")
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val session = graph.get<SessionStateRepository>()
            val retained = graph.get<ObserveAssetEditsUseCase>()(0)
                .distinctUntilChanged()
                .produceIn(this)
            assertTrue(retained.receive().isEmpty())
            assertFailsWith<IllegalStateException> { session.mutate<Unit> { error("Logout failed") } }
            val allowed = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val editor = graph.get<GetCropEditorDataUseCase>()("live", allowed).getOrThrow()
            val saved = assertIs<CropSaveResult.Accepted>(graph.get<SaveAssetCropAction>()(editor, recrop))
            assertEquals(saved.state, retained.receive().getValue("live"))
            session.mutate { graph.get<AssetRepository>().clearCacheForSessionMutation() }
            assertTrue(retained.receiveCatching().isClosed)
        }
    }

    @Test
    fun uncertainWriteIsReadBackOnceAndLiveOnlyRevisionSurvivesReopenAndRepeatedRefresh() = runTest {
        var actions = crop
        var writes = 0
        var reloads = 0
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> grants
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/live" -> source.replace("legacy", "live")
                "/api/assets/live/edits" -> {
                    if (request.method == HttpMethod.Put) {
                        writes++
                        if (writes == 2) actions = moved
                        return@MockEngine respond("uncertain", HttpStatusCode.ServiceUnavailable)
                    }
                    edits(actions).replace("legacy", "live")
                }
                "/api/assets/live/thumbnail" -> {
                    assertEquals("preview", request.url.parameters["size"])
                    assertEquals("true", request.url.parameters["edited"])
                    reloads++
                    return@MockEngine respond("same old pixels")
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val allowed = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val editor = graph.get<GetCropEditorDataUseCase>()("live", allowed).getOrThrow()
            val save = graph.get<SaveAssetCropAction>()
            assertEquals(CropSaveResult.UnknownOutcome, save(editor, recrop))
            assertEquals(1, writes)
            assertNull(fixture.database.assetDao().getEditRevision("live"))
            val accepted = assertIs<CropSaveResult.Accepted>(save(editor, recrop)).state.image
            assertTrue(accepted.needsRefresh)
            assertTrue(fixture.database.assetDao().getAssetsByIds(listOf("live")).isEmpty())
            fixture.reopen()
            val reopened = fixture.graph.koin
            val observe = reopened.get<ObserveAssetEditsUseCase>()
            suspend fun current() = observe(0).first().getValue("live").image
            assertEquals(accepted, current())
            val action = reopened.get<SaveAssetCropAction>()
            assertFalse(action.refresh(accepted) { false })
            assertEquals(accepted, current())
            val client = reopened.get<HttpClient>()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val late = async {
                action.refresh(accepted) {
                    started.complete(Unit)
                    finish.await()
                    true
                }
            }
            started.await()
            try {
                assertTrue(action.refresh(accepted) { url -> client.get(url).bodyAsText() == "same old pixels" })
            } finally {
                finish.complete(Unit)
            }
            assertFalse(late.await())
            val refreshed = current()
            assertFalse(refreshed.needsRefresh)
            assertEquals(accepted.revision, refreshed.revision)
            assertFalse(action.refresh(accepted) { error("Superseded refresh") })
            assertTrue(action.refresh(refreshed) { url -> client.get(url).bodyAsText() == "same old pixels" })
            assertNotEquals(refreshed.revision, current().revision)
            assertEquals(2, reloads)
            assertEquals(2, writes)
            fixture.reopen()
            assertFalse(assertNotNull(fixture.database.assetDao().getEditRevision("live")).needsRefresh)
        }
    }

    @Test
    fun removalPreservesOtherActionsAndLogoutCancelsAnInFlightWrite() = runTest {
        var actions = "$crop,$mirror"
        val entered = CompletableDeferred<Unit>()
        val writes = mutableListOf<HttpMethod>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/api-keys/me" -> """{"permissions":["all"]}"""
                "/api/users/me" -> """{"id":"owner"}"""
                "/api/assets/legacy" -> source
                "/api/assets/legacy/edits" -> {
                    when (request.method) {
                        HttpMethod.Put -> {
                            writes += request.method
                            if (writes.size == 3) {
                                entered.complete(Unit)
                                awaitCancellation()
                            }
                            actions = mirror
                        }
                        HttpMethod.Delete -> {
                            writes += request.method
                            actions = ""
                            return@MockEngine respond("", HttpStatusCode.NoContent)
                        }
                    }
                    edits(actions)
                }
                else -> error("Unexpected request")
            }
            respond(body, headers = json)
        }
        TimelineUpgradeFixture(version = 4, engine = engine).use { fixture ->
            val graph = fixture.graph.koin
            val allowed = assertNotNull(graph.get<GetCropPermissionsUseCase>()(0))
            val load = graph.get<GetCropEditorDataUseCase>()
            val save = graph.get<SaveAssetCropAction>()
            assertIs<CropSaveResult.Accepted>(save(load("legacy", allowed).getOrThrow(), CropChange.Remove))
            actions = crop
            assertIs<CropSaveResult.Accepted>(save(load("legacy", allowed).getOrThrow(), CropChange.Remove))
            assertFalse(fixture.database.assetDao().getTimelineAssets("2026-01").single().isEdited)
            actions = crop
            val editor = load("legacy", allowed).getOrThrow()
            val pending = async { save(editor, recrop) }
            entered.await()
            assertEquals(CropSaveResult.Busy, save(editor, recrop))
            graph.get<SessionStateRepository>().mutate { graph.get<AssetRepository>().clearCacheForSessionMutation() }
            pending.join()
            assertTrue(pending.isCancelled)
            assertFailsWith<StaleSessionOperationException> { save(editor, recrop) }
            assertTrue(fixture.database.assetDao().getEditRevisions().isEmpty())
            assertEquals(listOf(HttpMethod.Put, HttpMethod.Delete, HttpMethod.Put), writes)
        }
    }
}
