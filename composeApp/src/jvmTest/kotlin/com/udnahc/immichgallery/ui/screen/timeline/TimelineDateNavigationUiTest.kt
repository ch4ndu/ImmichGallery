package com.udnahc.immichgallery.ui.screen.timeline

import androidx.lifecycle.viewModelScope
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.graphics.toAwtImage
import java.io.File
import javax.imageio.ImageIO
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.TimelineMosaicCacheRepository
import com.udnahc.immichgallery.data.repository.TimelineRepository
import com.udnahc.immichgallery.data.repository.TimelineUpgradeFixture
import com.udnahc.immichgallery.ui.navigation.MainScreen
import com.udnahc.immichgallery.ui.navigation.TopBarOverlay
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.domain.model.AssetGroupDisplayLabel
import com.udnahc.immichgallery.domain.model.MosaicBandItem
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelineDateTarget
import com.udnahc.immichgallery.domain.model.TimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelinePageIndex
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.koin.compose.KoinIsolatedContext
import org.koin.compose.viewmodel.koinViewModel
import kotlinx.datetime.LocalDate
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineDateNavigationUiTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var listState: LazyListState
    private var cancelNavigation: () -> Unit = {}
    private var state by mutableStateOf(timelineState(exact = false))
    private val targetedBuckets = mutableListOf<Int>()
    private var navigationMounted by mutableStateOf(true)
    private var dateActions by mutableStateOf<TimelineDateNavigationActions?>(null)
    private val updateActions: (TimelineDateNavigationActions?) -> Unit = { dateActions = it }
    private val externalDate = LocalDate(2024, 2, 17)
    private val externalAcceptances = mutableListOf<Boolean>()

    private fun show(
        externalControls: Boolean = false,
        resolve: suspend (LocalDate) -> Result<TimelineDateTarget?>
    ) {
        compose.setContent {
            MaterialTheme {
                listState = rememberLazyListState()
                val reconciler = remember { TimelineScrollAnchorReconciler() }
                if (navigationMounted) {
                    cancelNavigation = TimelineDateNavigation(
                        state, listState, reconciler, updateActions, resolve,
                        { 1900..2100 },
                        { bucket, _ -> targetedBuckets.add(bucket) }
                    )
                }
                Column {
                    TopBarOverlay(
                        title = "Timeline",
                        barColor = MaterialTheme.colorScheme.background,
                        isServerOnline = true,
                        isSyncing = false,
                        showRefresh = false,
                        onRefresh = {},
                        onLogout = {},
                        logoutEnabled = true,
                        dateNavigationActions = dateActions
                    )
                    if (externalControls) {
                        Button(
                            enabled = dateActions != null,
                            onClick = { externalAcceptances.add(dateActions?.showDate(externalDate) == true) }
                        ) { Text("External date request") }
                        Button(onClick = { dateActions?.cancel() }) { Text("Cancel external date") }
                    }
                    LazyColumn(state = listState) {
                        items(100) { index ->
                            Box(Modifier.height(80.dp)) { Text("Photo row $index") }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun offlinePartialTimelineKeepsTheCachedAlbumReachableFromTheShell() {
        TimelineUpgradeFixture().use { fixture ->
            runBlocking { fixture.verifyPartialTimeline() }
            fixture.online = false
            fixture.reopen()
            var mounted by mutableStateOf(true)
            var openedAlbum: String? = null
            compose.setContent {
                if (mounted) {
                    KoinIsolatedContext(fixture.graph) {
                        CompositionLocalProvider(LocalAppActive provides false) {
                            MaterialTheme {
                                MainScreen(
                                    onAlbumClick = { openedAlbum = it },
                                    onPersonClick = { _, _ -> },
                                    onFavoritesClick = {},
                                    onMemoriesClick = {},
                                    onLogout = {}
                                )
                            }
                        }
                    }
                }
            }
            try {
                val pendingText = "Some Timeline months are unavailable until they sync."
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(hasText(pendingText)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(pendingText).assertIsDisplayed()
                val connectionError = hasText("No connection to server", substring = true)
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(connectionError).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(connectionError).assertIsDisplayed()
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(hasText("January 2026")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("People").assertIsDisplayed()
                val selectAlbums = assertNotNull(
                    compose.onNodeWithContentDescription("Albums")
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action
                )
                compose.runOnUiThread { assertTrue(selectAlbums()) }
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(hasText("Cached album")).fetchSemanticsNodes().isNotEmpty()
                }
                val openAlbum = assertNotNull(
                    compose.onNodeWithText("Cached album")
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action
                )
                compose.runOnUiThread { assertTrue(openAlbum()) }
                compose.runOnIdle { assertEquals("cached-album", openedAlbum) }
            } finally {
                compose.runOnIdle { mounted = false }
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun destinationRefreshMovesTheOnlyLoadedSourcePhotoEvenWhenSourceRefreshFails() {
        TimelineUpgradeFixture().use { fixture ->
            val destination = "2026-01"
            val source = "2026-02"
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            runBlocking {
                fixture.verifyPartialTimeline()
                val dao = fixture.database.timelineDao()
                dao.replaceBucketRefs(destination, listOf(TimelineAssetCrossRef(destination, "before", 0)))
                dao.replaceBucketRefs(source, listOf(TimelineAssetCrossRef(source, "after", 0)))
                fixture.database.assetDao().refreshTimelineBucketSnapshots(listOf(destination, source))
                timeline.markColdTimelineSyncComplete()
            }
            withMountedTimeline(fixture) { model ->
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.state.value.pageIndex.bucketPageCounts == listOf(1, 1) &&
                        model.state.value.pageIndex.loadedAssetPageIndexes.size == 2
                }
                runBlocking {
                    timeline.syncBucketAssets(destination).getOrThrow()
                    fixture.online = false
                    assertTrue(timeline.syncBucketAssets(source).isFailure)
                }
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.state.value.pageIndex.bucketPageCounts == listOf(0, 2) &&
                        model.assetsForRender(source)?.isEmpty() == true &&
                        model.assetsForRender(destination)?.map { it.id } == listOf("after", "before")
                }
                assertEquals(2, model.state.value.pageIndex.totalPages)
                assertEquals(0, runBlocking { model.getGlobalPhotoIndex("after") })
                assertEquals(1, runBlocking { model.getGlobalPhotoIndex("before") })
            }
        }
    }

    @Test
    fun warmMonthCountMismatchOffersLocalRetryAndVerifiedZeroRemainsEmpty() {
        TimelineUpgradeFixture().use { fixture ->
            val month = "2026-01"
            val empty = "2026-02"
            val refs = runBlocking {
                fixture.verifyPartialTimeline()
                fixture.graph.koin.get<TimelineRepository>().markColdTimelineSyncComplete()
                val dao = fixture.database.timelineDao()
                val refs = fixture.database.assetDao().getTimelineAssets(month).mapIndexed { index, asset ->
                    TimelineAssetCrossRef(month, asset.id, index, asset.createdAt)
                }
                // The competing ref explains the empty sibling, but not the missing second photo.
                dao.replaceBucketRefs(empty, listOf(TimelineAssetCrossRef(empty, "after", 0)))
                dao.replaceBucketRefs(month, refs.take(1))
                refs
            }
            fixture.online = false
            fixture.reopen()
            val requests = fixture.bucketRequests
            withMountedTimeline(fixture) { model ->
                val failure = "Failed to load. Tap to retry."
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodes(hasText(failure)).fetchSemanticsNodes().isNotEmpty()
                }
                assertNull(model.assetsForRender(month))
                assertEquals(2, model.state.value.pageIndex.totalPages)
                model.loadBucketAssets(empty)
                compose.waitUntil(timeoutMillis = 5_000) { model.assetsForRender(empty)?.isEmpty() == true }
                runBlocking { fixture.database.timelineDao().replaceBucketRefs(month, refs) }
                compose.onNodeWithText(failure).performClick()
                compose.waitUntil(timeoutMillis = 5_000) {
                    model.state.value.displayItems.any { it is RowItem } &&
                        compose.onAllNodes(hasText(failure)).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(listOf("after", "before"), model.assetsForRender(month)?.map { it.id })
                assertEquals(requests, fixture.bucketRequests)
            }
        }
    }

    @Test
    fun retryResubscribesAfterWarmVerificationReadFails() {
        TimelineUpgradeFixture().use { fixture ->
            runBlocking {
                fixture.verifyPartialTimeline()
                fixture.graph.koin.get<TimelineRepository>().markColdTimelineSyncComplete()
            }
            fixture.online = false
            fixture.reopen()
            val requests = fixture.bucketRequests
            runBlocking {
                fixture.database.useWriterConnection {
                    it.execSQL("ALTER TABLE timeline_bucket_snapshots RENAME TO unavailable_snapshots")
                }
            }
            withMountedTimeline(fixture) { model ->
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.verificationFailed.value &&
                        compose.onAllNodes(hasText("Failed to load timeline")).fetchSemanticsNodes().isNotEmpty()
                }
                runBlocking {
                    fixture.database.useWriterConnection {
                        it.execSQL("ALTER TABLE unavailable_snapshots RENAME TO timeline_bucket_snapshots")
                    }
                }
                compose.onNodeWithText("Retry").performClick()
                compose.waitUntil(timeoutMillis = 10_000) {
                    !model.verificationFailed.value && model.state.value.displayItems.any { it is RowItem }
                }
                assertEquals(2, model.state.value.pageIndex.totalPages)
                assertEquals(requests, fixture.bucketRequests)
            }
        }
    }

    @Test
    fun mosaicIgnoresRowZoomEvenWithLegacyZoomEnabledAndStandardStillPersistsIt() {
        TimelineUpgradeFixture().use { fixture ->
            val config = fixture.graph.koin.get<ServerConfigRepository>()
            val mosaic = ViewConfig(
                mosaicEnabled = true,
                cacheMosaicResults = false,
                disableZoomWhenMosaicEnabled = false
            )
            config.setViewConfig(mosaic)
            fixture.catalog = "[]"
            withMountedTimeline(fixture) { model ->
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.state.value.hasVerifiedCatalog && !model.isBuilding.value
                }
                val original = model.state.value.targetRowHeight
                val bounds = model.state.value.rowHeightBounds
                val target = if (original == bounds.max) bounds.min else bounds.max
                compose.runOnIdle {
                    model.setTargetRowHeight(target)
                    model.setViewConfig(mosaic.copy(mosaicEnabled = false))
                }
                compose.waitUntil(timeoutMillis = 5_000) { !model.state.value.viewConfig.mosaicEnabled }
                assertEquals(original, model.state.value.targetRowHeight)
                assertFalse(config.hasTargetRowHeight(RowHeightScope.TIMELINE))
                compose.runOnIdle { model.setTargetRowHeight(target) }
                compose.waitUntil(timeoutMillis = 5_000) {
                    model.state.value.targetRowHeight == target &&
                        config.hasTargetRowHeight(RowHeightScope.TIMELINE)
                }
                assertEquals(target, config.getTargetRowHeight(RowHeightScope.TIMELINE))
            }
        }
    }

    @Test
    fun cachedMosaicResizeKeepsVisiblePhotosWithoutScrollOrRefresh() {
        val month = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            val ids = List(8) { "photo-$it" }
            fixture.verifiedPhotos = ids.mapIndexed { index, id -> id to "2026-01-15T12:00:0${ids.lastIndex - index}Z" }
            fixture.catalog = """[{"timeBucket":"$month","count":${ids.size}}]"""
            runBlocking {
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                assertEquals(month, timeline.syncBuckets().getOrThrow().buckets.single().timeBucket)
                assertTrue(timeline.syncBucketAssets(month).getOrThrow().changed)
                timeline.markColdTimelineSyncComplete()
            }
            fixture.online = false
            fixture.reopen()
            fixture.graph.koin.get<ServerConfigRepository>().setViewConfig(ViewConfig())
            var viewport by mutableStateOf(Modifier.requiredSize(360.dp, 720.dp))
            withMountedTimeline(fixture, viewport = { viewport }) { model ->
                fun TimelineState.hasPhotos() = displayIndex.assetDisplayIndexById.keys.containsAll(ids)
                fun awaitPhotos(width: Int, height: Int) {
                    val bounds = rowHeightBoundsForViewport(height.toFloat())
                    compose.waitUntil(timeoutMillis = 10_000) {
                        val skeleton = model.timelineSkeleton.value
                        skeleton.status == TimelineSkeletonLoadStatus.Loaded &&
                            skeleton.identity?.geometryRequest?.availableWidth == width.toFloat() &&
                            model.state.value.rowHeightBounds == bounds && model.state.value.hasPhotos()
                    }
                    val band = model.state.value.displayItems.filterIsInstance<MosaicBandItem>().first()
                    assertEquals(width.toFloat(), band.tiles.maxOf { it.x + it.width }, 0.01f)
                }
                awaitPhotos(360, 720)
                val requests = fixture.bucketRequests
                val blank = model.viewModelScope.async(Dispatchers.Unconfined) {
                    model.state.first { !it.hasPhotos() }
                }
                // Hold the new layout's Room write so even a tiny library has a visible rebuild interval.
                val progress = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
                runBlocking {
                    fixture.database.useWriterConnection { writer ->
                        writer.immediateTransaction {
                            compose.runOnIdle { viewport = Modifier.requiredSize(760.dp, 680.dp) }
                            compose.waitUntil(timeoutMillis = 10_000) {
                                model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Loading &&
                                    compose.onAllNodes(progress).fetchSemanticsNodes().isNotEmpty()
                            }
                            compose.onNode(progress).assertIsDisplayed()
                            assertTrue(model.state.value.hasPhotos())
                        }
                    }
                }
                awaitPhotos(760, 680)
                compose.onNode(progress).assertDoesNotExist()
                // A real cache failure must leave local Retry reachable over the held photos.
                fixture.rejectMosaicWrites()
                compose.runOnIdle { viewport = Modifier.requiredSize(680.dp, 760.dp) }
                val retry = "Failed to load. Tap to retry."
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Failed &&
                        compose.onAllNodes(hasText(retry)).fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue(model.state.value.hasPhotos())
                fixture.allowMosaicWrites()
                compose.onNodeWithText(retry).assertIsDisplayed().performClick()
                awaitPhotos(680, 760)
                compose.onNodeWithText(retry).assertDoesNotExist()
                compose.runOnIdle { viewport = Modifier.requiredSize(360.dp, 720.dp) }
                awaitPhotos(360, 720)
                assertFalse(blank.isCompleted, "Resize replaced a loaded month with placeholders")
                assertEquals(requests, fixture.bucketRequests)
            }
        }
    }

    @Test
    fun cropInLoadedMonthRebuildsBothMosaicGroupsWithoutRetry() {
        val month = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            fixture.catalog = """[{"timeBucket":"$month","count":2}]"""
            runBlocking {
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                timeline.syncBuckets().getOrThrow()
                timeline.syncBucketAssets(month).getOrThrow()
                timeline.markColdTimelineSyncComplete()
            }
            fixture.online = false
            fixture.reopen()
            fixture.graph.koin.get<ServerConfigRepository>().setViewConfig(ViewConfig())
            withMountedTimeline(fixture) { model ->
                fun renderedPhoto() = model.state.value.displayItems.firstNotNullOfOrNull { item ->
                    when (item) {
                        is RowItem -> item.photos.firstOrNull { it.asset.id == "after" }
                        is MosaicBandItem -> item.tiles.firstOrNull { it.photo.asset.id == "after" }?.photo
                        else -> null
                    }
                }?.asset
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Loaded && renderedPhoto() != null
                }
                val failure = model.viewModelScope.async(Dispatchers.Unconfined) {
                    model.timelineSkeleton.first { it.status == TimelineSkeletonLoadStatus.Failed }
                }
                repeat(20) { i ->
                    val ratio = if (i % 2 == 0) 0.5f else 1.5f
                    // Mirror the crop commit while the original photo is already visible.
                    runBlocking {
                        val dao = fixture.database.assetDao()
                        fixture.database.useWriterConnection { writer ->
                            writer.immediateTransaction {
                                val original = dao.getAssetsByIds(listOf("after")).single()
                                dao.upsertAssetsRefreshingTimelineSnapshots(
                                    listOf(original.copy(aspectRatio = ratio, isEdited = true, editsResolved = true))
                                )
                                dao.upsertEditRevision(AssetEditRevisionEntity(original.id, "crop-$i", true))
                            }
                        }
                    }
                    compose.waitUntil(timeoutMillis = 10_000) {
                        assertFalse(failure.isCompleted, "Crop entered Mosaic layout failure")
                        model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Loaded &&
                            renderedPhoto()?.let { it.isEdited && it.aspectRatio == ratio } == true
                    }
                    val identity = assertNotNull(model.timelineSkeleton.value.identity)
                    val cache = fixture.graph.koin.get<TimelineMosaicCacheRepository>()
                    runBlocking {
                        for (group in listOf(TimelineGroupSize.MONTH, TimelineGroupSize.DAY)) {
                            val skeleton = cache.getTimelineMosaicSkeleton(
                                group, identity.columnCount, model.state.value.viewConfig.mosaicFamilies,
                                identity.geometryRequest, setOf(month)
                            ).getOrThrow()
                            assertEquals(2, skeleton.buckets[month]?.assetCount)
                        }
                    }
                }
                assertFalse(failure.isCompleted)
            }
        }
    }

    @Test
    fun firstMosaicLayoutFailureOffersRetryAndRecoversOffline() {
        val month = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            fixture.catalog = """[{"timeBucket":"$month","count":2}]"""
            runBlocking {
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                timeline.syncBuckets().getOrThrow()
                timeline.syncBucketAssets(month).getOrThrow()
                timeline.markColdTimelineSyncComplete()
            }
            checkOfflineMosaicLayoutRetry(fixture, month)
        }
    }

    @Test
    fun verifiedEmptyMonthDoesNotHideMosaicRetryWhenPendingMonthVerifies() {
        checkMosaicRetryAfterEmptyMonth()
    }

    @Test
    fun localMosaicRetryPreservesServerRefreshError() {
        checkMosaicRetryAfterEmptyMonth(preserveServerError = true)
    }

    private fun checkMosaicRetryAfterEmptyMonth(preserveServerError: Boolean = false) {
        val emptyMonth = "2026-02"
        val populatedMonth = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            fixture.catalog = """[{"timeBucket":"$emptyMonth","count":0}]"""
            runBlocking {
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                timeline.syncBuckets().getOrThrow()
                timeline.syncBucketAssets(emptyMonth).getOrThrow()
                timeline.markColdTimelineSyncComplete()
            }

            checkOfflineMosaicLayoutRetry(fixture, populatedMonth, preserveServerError) { model ->
                val empty = "No photos or videos in Timeline"
                val pending = "Some Timeline months are unavailable until they sync."
                compose.waitUntil(timeoutMillis = 10_000) {
                    val state = model.state.value
                    state.lastSyncedAt != null && !state.isSyncing &&
                        model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Loaded &&
                        compose.onAllNodes(hasText(empty)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(empty).assertIsDisplayed()

                if (preserveServerError) {
                    val serverError = hasText("Cannot connect to server", substring = true)
                    compose.runOnIdle { model.refreshAll() }
                    compose.waitUntil(timeoutMillis = 10_000) {
                        !model.state.value.isSyncing &&
                            compose.onAllNodes(serverError).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNode(serverError).assertIsDisplayed()
                    assertEquals(TimelineSkeletonLoadStatus.Loaded, model.timelineSkeleton.value.status)
                }

                fixture.online = true
                try {
                    val timeline = fixture.graph.koin.get<TimelineRepository>()
                    fixture.catalog = """[
                        {"timeBucket":"$emptyMonth","count":0},
                        {"timeBucket":"$populatedMonth","count":2}
                    ]"""
                    runBlocking { timeline.syncBuckets().getOrThrow() }
                    compose.waitUntil(timeoutMillis = 5_000) {
                        val state = model.state.value
                        state.hasPendingMonths && state.pageIndex.totalPages == 0 &&
                            state.buckets.singleOrNull()?.timeBucket == emptyMonth &&
                            compose.onAllNodes(hasText(pending)).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodes(hasText("February 2026")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText(pending).assertIsDisplayed()
                    assertTrue(compose.onAllNodes(hasText(empty)).fetchSemanticsNodes().isEmpty())

                    runBlocking { timeline.syncBucketAssets(populatedMonth).getOrThrow() }
                } finally {
                    fixture.online = false
                }
                compose.waitUntil(timeoutMillis = 10_000) {
                    val state = model.state.value
                    // The blocking screen can show the failure before the grid's debounced banner is published.
                    !state.hasPendingMonths && state.bannerError != null &&
                        model.timelineSkeleton.value.status == TimelineSkeletonLoadStatus.Failed
                }
            }
        }
    }

    private fun TimelineUpgradeFixture.rejectMosaicWrites() = runBlocking {
        database.useWriterConnection { writer ->
            writer.execSQL(
                """CREATE TRIGGER reject_mosaic_layout BEFORE INSERT ON timeline_bucket_geometry
                    BEGIN SELECT RAISE(ABORT, 'test Mosaic write failure'); END"""
            )
        }
    }

    private fun TimelineUpgradeFixture.allowMosaicWrites() = runBlocking {
        database.useWriterConnection { writer ->
            writer.execSQL("DROP TRIGGER reject_mosaic_layout")
        }
    }

    private fun checkOfflineMosaicLayoutRetry(
        fixture: TimelineUpgradeFixture,
        month: String,
        preserveServerError: Boolean = false,
        beforeFailure: (TimelineViewModel) -> Unit = {}
    ) {
        fixture.online = false
        fixture.reopen()
        fixture.graph.koin.get<ServerConfigRepository>().setViewConfig(ViewConfig())
        fixture.rejectMosaicWrites()

        withMountedTimeline(fixture) { model ->
            beforeFailure(model)

            val error = "Failed to prepare Mosaic cache"
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(error).assertIsDisplayed()
            compose.onNodeWithText("Retry").assertIsDisplayed()
            assertTrue(compose.onAllNodes(hasText("No photos or videos in Timeline")).fetchSemanticsNodes().isEmpty())
            compose.runOnIdle {
                assertEquals(2, model.state.value.pageIndex.totalPages)
                assertEquals(TimelineSkeletonLoadStatus.Failed, model.timelineSkeleton.value.status)
            }

            fixture.allowMosaicWrites()
            compose.onNodeWithText("Retry").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                model.state.value.displayItems.any { it is RowItem || it is MosaicBandItem }
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(hasText("January 2026")).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(TimelineSkeletonLoadStatus.Loaded, model.timelineSkeleton.value.status)
            assertEquals(setOf("after", "before"),
                model.assetsForRender(month).orEmpty().map { it.id }.toSet())
            val serverError = hasText("Cannot connect to server", substring = true)
            compose.waitUntil(timeoutMillis = 5_000) {
                val banner = model.state.value.bannerError
                val bannerSettled = banner == ConnectionUiMessage.CannotConnectToServer ||
                    (!preserveServerError && banner == null)
                bannerSettled && compose.onAllNodes(hasText(error, substring = true)).fetchSemanticsNodes().isEmpty()
            }
            if (preserveServerError) {
                compose.onNode(serverError).assertIsDisplayed()
            } else {
                assertTrue(
                    compose.onAllNodes(serverError).fetchSemanticsNodes().isEmpty(),
                    "The restored offline grid still displays a server connection failure after local Retry"
                )
            }
            assertTrue(compose.onAllNodes(hasText("Connected to server")).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun coldTimelineDisplaysPhotosFromDateOnlyCatalogKeys() {
        val month = "2026-01-01"
        TimelineUpgradeFixture(verifiedMonthKey = month).use { fixture ->
            fixture.catalog = """[{"timeBucket":"$month","count":2}]"""
            withMountedTimeline(fixture) { model ->
                val incompatible = hasText("This Immich server returned an incompatible Timeline response", substring = true)
                compose.waitUntil(timeoutMillis = 10_000) {
                    (model.state.value.pageIndex.totalPages == 2 && model.state.value.displayItems.any { it is RowItem }) ||
                        compose.onAllNodes(incompatible).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(incompatible).assertDoesNotExist()
                assertEquals(setOf("after", "before"), model.assetsForRender(month).orEmpty().map { it.id }.toSet())
            }
        }
    }

    @Test
    fun coldUnknownMonthVisibilityShowsCompatibilityErrorAlongsideVerifiedPhotos() {
        val goodMonth = "2026-01"
        val incompatibleMonth = "2026-03"
        TimelineUpgradeFixture(incompatibleMonth = incompatibleMonth).use { fixture ->
            fixture.catalog = """[
                {"timeBucket":"$incompatibleMonth","count":1},
                {"timeBucket":"$goodMonth","count":2}
            ]"""
            withMountedTimeline(fixture) { model ->
                val pending = "Some Timeline months are unavailable until they sync."
                val compatibilityError = hasText(
                    "This Immich server returned an incompatible Timeline response",
                    substring = true
                )
                compose.waitUntil(timeoutMillis = 10_000) {
                    !model.isBuilding.value &&
                        model.state.value.pageIndex.totalPages == 2 &&
                        model.state.value.displayItems.any { it is RowItem } &&
                        compose.onAllNodes(hasText(pending)).fetchSemanticsNodes().isNotEmpty()
                }

                compose.onNodeWithText(pending).assertIsDisplayed()
                assertEquals(setOf("after", "before"), model.assetsForRender(goodMonth).orEmpty().map { it.id }.toSet())
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(compatibilityError).fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodes(hasText("No connection to server", substring = true))
                            .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(compatibilityError).assertIsDisplayed()
                compose.onNodeWithContentDescription("Dismiss").performClick()
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(compatibilityError).fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithText(pending).assertIsDisplayed()
                assertEquals(2, model.state.value.pageIndex.totalPages)
            }
        }
    }

    @Test
    fun coldInvalidCatalogShowsCompatibilityErrorAndKeepsVerifiedPhotos() {
        TimelineUpgradeFixture().use { fixture ->
            runBlocking { fixture.verifyPartialTimeline() }
            fixture.catalog = """[{"timeBucket":"2026-13","count":2}]"""
            fixture.reopen()

            withMountedTimeline(fixture) { model ->
                val compatibilityError = hasText(
                    "This Immich server returned an incompatible Timeline response",
                    substring = true
                )
                compose.waitUntil(timeoutMillis = 10_000) {
                    model.state.value.displayItems.any { it is RowItem } &&
                        (compose.onAllNodes(compatibilityError).fetchSemanticsNodes().isNotEmpty() ||
                            compose.onAllNodes(hasText("No connection to server", substring = true))
                                .fetchSemanticsNodes().isNotEmpty())
                }
                compose.onNode(compatibilityError).assertIsDisplayed()
                compose.onNodeWithText("Some Timeline months are unavailable until they sync.").assertIsDisplayed()
                assertEquals(2, model.state.value.pageIndex.totalPages)
                assertEquals(setOf("after", "before"), model.assetsForRender("2026-01").orEmpty().map { it.id }.toSet())
            }
        }
    }

    @Test
    fun coldCatalogMarkerWriteFailureShowsCacheErrorAndKeepsVerifiedPhotos() {
        val month = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            runBlocking { fixture.verifyPartialTimeline() }
            fixture.catalog = """[{"timeBucket":"2026-03","count":80}]"""
            fixture.reopen()
            runBlocking { fixture.rejectMarkerWrites(TimelineRepository.SYNC_SCOPE_TIMELINE_BUCKETS) }

            withMountedTimeline(fixture) { model ->
                val cacheError = hasText("Failed to load timeline", substring = true)
                val pending = "Some Timeline months are unavailable until they sync."
                compose.waitUntil(timeoutMillis = 10_000) {
                    !model.isBuilding.value && model.state.value.pageIndex.totalPages == 2 &&
                        model.state.value.displayItems.any { it is RowItem }
                }
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(cacheError).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(cacheError).assertIsDisplayed()
                assertTrue(compose.onAllNodes(hasText("No connection to server", substring = true)).fetchSemanticsNodes().isEmpty())
                compose.onNodeWithText(pending).assertIsDisplayed()
                assertEquals(setOf("after", "before"), model.assetsForRender(month).orEmpty().map { it.id }.toSet())
                compose.onNodeWithContentDescription("Dismiss").performClick()
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(cacheError).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(2, model.state.value.pageIndex.totalPages)
            }
        }
    }

    @Test
    fun firstCatalogMarkerWriteFailureOffersColdRetry() {
        val month = "2026-01"
        TimelineUpgradeFixture().use { fixture ->
            fixture.catalog = """[{"timeBucket":"$month","count":2}]"""
            runBlocking { fixture.rejectMarkerWrites(TimelineRepository.SYNC_SCOPE_TIMELINE_BUCKETS) }

            withMountedTimeline(fixture) { model ->
                val cacheError = "Failed to load timeline"
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodes(hasText(cacheError)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(cacheError).assertIsDisplayed()
                compose.onNodeWithText("Retry").assertIsDisplayed()
                assertFalse(model.state.value.hasVerifiedCatalog)
                assertTrue(compose.onAllNodes(hasText("No connection to server", substring = true)).fetchSemanticsNodes().isEmpty())

                runBlocking { fixture.allowMarkerWrites() }
                compose.onNodeWithText("Retry").performClick()
                compose.waitUntil(timeoutMillis = 10_000) {
                    val state = model.state.value
                    state.hasVerifiedCatalog && state.pageIndex.totalPages == 2 &&
                        !model.isBuilding.value && state.displayItems.any { it is RowItem }
                }
                assertEquals(setOf("after", "before"), model.assetsForRender(month).orEmpty().map { it.id }.toSet())
                assertTrue(compose.onAllNodes(hasText(cacheError, substring = true)).fetchSemanticsNodes().isEmpty())
            }
        }
    }

    private fun withMountedTimeline(
        fixture: TimelineUpgradeFixture,
        viewport: () -> Modifier = { Modifier },
        exercise: (TimelineViewModel) -> Unit
    ) {
        var timelineViewModel: TimelineViewModel? = null
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) {
                KoinIsolatedContext(fixture.graph) {
                    CompositionLocalProvider(LocalAppActive provides false) {
                        MaterialTheme {
                            val viewModel: TimelineViewModel = koinViewModel()
                            SideEffect { timelineViewModel = viewModel }
                            Box(viewport()) { TimelineScreen(viewModel = viewModel) }
                        }
                    }
                }
            }
        }
        try {
            val model = compose.runOnIdle { assertNotNull(timelineViewModel) }
            exercise(model)
        } finally {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
            runBlocking { timelineViewModel?.viewModelScope?.coroutineContext?.job?.cancelAndJoin() }
        }
    }

    @Test
    fun calendarCancelDoesNotResolveOrMoveTheTimeline() {
        var requested = false
        show { requested = true; Result.success(TimelineDateTarget("2024-02", "target")) }
        openMenuItem("Jump to date")
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            assertFalse(requested)
            assertEquals(0, listState.firstVisibleItemIndex)
        }
    }

    @Test
    fun confirmingCalendarRevealsBucketThenExactPhotoAfterLayoutPublication() {
        val dates = mutableListOf<LocalDate>()
        show { date ->
            dates.add(date)
            Result.success(TimelineDateTarget("2024-02", "target"))
        }
        openMenuItem("Jump to date")
        val snapshot = compose.onNode(isDialog()).captureToImage().toAwtImage()
        val report = File("build/reports/timeline-date-navigation/calendar.png")
        report.parentFile.mkdirs()
        ImageIO.write(snapshot, "png", report)
        // Calendar day semantics expose a full date rather than the drawn day number.
        compose.onNode(hasText(" 1,", substring = true) and hasClickAction()).performClick()
        compose.onNode(hasText("Jump to date") and hasClickAction()).performClick()
        compose.waitUntil { targetedBuckets.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(1, dates.size)
            assertEquals(1, dates.single().day)
            assertEquals(1, targetedBuckets.last())
            assertTrue(listState.firstVisibleItemIndex >= 49)
            state = timelineState(exact = true)
        }
        compose.waitUntil { listState.layoutInfo.visibleItemsInfo.any { it.index == 75 } }
        compose.runOnIdle {
            assertTrue(listState.firstVisibleItemIndex >= 74)
        }
    }

    @Test
    fun explicitUserInteractionCancelsPendingResolution() {
        val result = CompletableDeferred<Result<TimelineDateTarget?>>()
        var started = false
        show { started = true; result.await() }
        openMenuItem("Back to today")
        compose.waitUntil { started }
        compose.runOnIdle { cancelNavigation() }
        compose.waitForIdle()
        result.complete(Result.success(TimelineDateTarget("2024-02", "target")))
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(targetedBuckets.isEmpty())
            assertEquals(0, listState.firstVisibleItemIndex)
        }
    }

    @Test
    fun cancellingAfterBucketJumpPreventsDelayedLayoutFromPullingUserBack() {
        show { Result.success(TimelineDateTarget("2024-02", "target")) }
        openMenuItem("Back to today")
        compose.waitUntil { targetedBuckets.isNotEmpty() }
        compose.runOnIdle {
            cancelNavigation()
            listState.requestScrollToItem(10)
        }
        compose.waitForIdle()
        compose.runOnIdle { state = timelineState(exact = true) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(10, listState.firstVisibleItemIndex) }
    }

    @Test
    fun repeatedTodaySupersedesThePreviousRequestEvenForTheSameDate() {
        val first = CompletableDeferred<Result<TimelineDateTarget?>>()
        var calls = 0
        show {
            calls++
            if (calls == 1) first.await()
            else Result.success(TimelineDateTarget("2024-02", null))
        }
        openMenuItem("Back to today")
        compose.waitUntil { calls == 1 }
        openMenuItem("Back to today")
        compose.waitUntil { targetedBuckets.isNotEmpty() }
        first.complete(Result.success(TimelineDateTarget("2024-03", "old")))
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(2, calls)
            assertTrue(targetedBuckets.all { it == 1 })
        }
    }

    @Test
    fun emptyTimelineDoesNotOfferDateNavigation() {
        state = TimelineState()
        show { Result.success(null) }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Jump to date").assertDoesNotExist()
        compose.onNodeWithText("Back to today").assertDoesNotExist()
    }

    @Test
    fun externalDateRevealsBucketThenExactPhotoAfterProjectionArrives() {
        val dates = mutableListOf<LocalDate>()
        show(externalControls = true) { date ->
            dates.add(date)
            Result.success(TimelineDateTarget("2024-02", "target"))
        }

        compose.onNodeWithText("External date request").performClick()
        compose.waitUntil { targetedBuckets.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf(externalDate), dates)
            assertEquals(listOf(true), externalAcceptances)
            assertEquals(1, targetedBuckets.last())
            assertTrue(listState.firstVisibleItemIndex >= 49)
            state = timelineState(exact = true)
        }
        compose.waitUntil { listState.layoutInfo.visibleItemsInfo.any { it.index == 75 } }
        compose.runOnIdle { assertTrue(listState.firstVisibleItemIndex >= 74) }
    }

    @Test
    fun repeatedExternalSameDateSupersedesDeferredFirstResolver() {
        val first = CompletableDeferred<Result<TimelineDateTarget?>>()
        val dates = mutableListOf<LocalDate>()
        show(externalControls = true) { date ->
            dates.add(date)
            if (dates.size == 1) first.await()
            else Result.success(TimelineDateTarget("2024-02", null))
        }

        compose.onNodeWithText("External date request").performClick()
        compose.waitUntil { dates.size == 1 }
        compose.onNodeWithText("External date request").performClick()
        compose.waitUntil { targetedBuckets.isNotEmpty() }
        first.complete(Result.success(TimelineDateTarget("2024-03", "old")))
        compose.waitForIdle()

        compose.runOnIdle {
            assertEquals(listOf(externalDate, externalDate), dates)
            assertEquals(listOf(true, true), externalAcceptances)
            assertTrue(targetedBuckets.all { it == 1 })
        }
    }

    @Test
    fun loadingThenReadyEmptyRegistersExternalActionAndShowsFailureWithoutDateMenu() {
        state = TimelineState(isLoading = true)
        var resolverCalls = 0
        show(externalControls = true) { resolverCalls++; Result.success(null) }
        compose.onNodeWithText("External date request").assertIsNotEnabled()
        compose.runOnIdle {
            assertNull(dateActions)
            state = TimelineState(isSourceReady = true)
        }
        compose.waitUntil { dateActions != null }
        compose.onNodeWithText("External date request").performClick()
        compose.onNodeWithText(
            "Could not find a cached date to jump to. Refresh the Timeline and try again."
        ).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, resolverCalls)
            assertEquals(listOf(true), externalAcceptances)
            assertFalse(assertNotNull(dateActions).canOpenDateMenu)
            assertTrue(targetedBuckets.isEmpty())
        }
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Jump to date").assertDoesNotExist()
        compose.onNodeWithText("Back to today").assertDoesNotExist()
    }

    @Test
    fun externalCancellationAfterBucketJumpRejectsLaterExactProjection() {
        show(externalControls = true) { Result.success(TimelineDateTarget("2024-02", "target")) }
        compose.onNodeWithText("External date request").performClick()
        compose.waitUntil { targetedBuckets.isNotEmpty() }

        compose.onNodeWithText("Cancel external date").performClick()
        compose.runOnIdle { listState.requestScrollToItem(10) }
        compose.waitForIdle()
        compose.runOnIdle { state = timelineState(exact = true) }
        compose.waitForIdle()

        compose.runOnIdle { assertEquals(10, listState.firstVisibleItemIndex) }
    }

    @Test
    fun disposalRejectsCapturedExternalActionsAndDeferredResult() {
        val result = CompletableDeferred<Result<TimelineDateTarget?>>()
        var resolverStarted = false
        show(externalControls = true) { resolverStarted = true; result.await() }
        val oldActions = compose.runOnIdle { assertNotNull(dateActions) }
        compose.onNodeWithText("External date request").performClick()
        compose.waitUntil { resolverStarted }

        compose.runOnIdle { navigationMounted = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull(dateActions)
            assertFalse(oldActions.showDate(externalDate))
        }
        result.complete(Result.success(TimelineDateTarget("2024-02", "target")))
        compose.waitForIdle()

        compose.runOnIdle {
            assertTrue(targetedBuckets.isEmpty())
            assertEquals(0, listState.firstVisibleItemIndex)
        }
    }

    private fun openMenuItem(label: String) {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText(label).performClick()
    }

    private fun timelineState(exact: Boolean) = TimelineState(
        buckets = listOf(
            TimelineBucket(AssetGroupDisplayLabel.Month(2024, 3), "2024-03", 50),
            TimelineBucket(AssetGroupDisplayLabel.Month(2024, 2), "2024-02", 50)
        ),
        pageIndex = TimelinePageIndex(listOf(0, 50), listOf(50, 50), 100),
        displayIndex = TimelineDisplayIndex(
            bucketByDisplayIndex = List(100) { if (it < 50) 0 else 1 },
            displayIndexesByBucket = mapOf(0 to (0..49).toList(), 1 to (50..99).toList()),
            assetDisplayIndexById = if (exact) mapOf("target" to 75) else emptyMap(),
            gridKeyByDisplayIndex = List(100) { "row_$it" }
        )
    )
}
