package com.udnahc.immichgallery.ui.screen.memories

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.udnahc.immichgallery.domain.model.Memory
import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.ui.component.DetailTopBar
import com.udnahc.immichgallery.ui.component.PhotoOverlayInitialIndexResolution
import com.udnahc.immichgallery.ui.component.PhotoOverlayHost
import com.udnahc.immichgallery.ui.component.ScrollbarOverlay
import com.udnahc.immichgallery.ui.component.SlideshowWindowLaunch
import com.udnahc.immichgallery.ui.component.StaticPhotoOverlay
import com.udnahc.immichgallery.ui.component.ThumbnailCell
import com.udnahc.immichgallery.ui.component.localizedMonthName
import com.udnahc.immichgallery.ui.component.rememberSlideshowWindowLauncher
import com.udnahc.immichgallery.ui.model.asText
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.PhotoOverlayReturnTarget
import com.udnahc.immichgallery.ui.util.dateFromPickerMillis
import com.udnahc.immichgallery.ui.util.dateToPickerMillis
import com.udnahc.immichgallery.ui.util.systemBarFadeIn
import com.udnahc.immichgallery.ui.util.systemBarFadeOut
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.cancel
import immichgallery.composeapp.generated.resources.date_group_day
import immichgallery.composeapp.generated.resources.done
import immichgallery.composeapp.generated.resources.ic_arrow_forward
import immichgallery.composeapp.generated.resources.ic_back
import immichgallery.composeapp.generated.resources.items_count
import immichgallery.composeapp.generated.resources.loading_memories
import immichgallery.composeapp.generated.resources.memories
import immichgallery.composeapp.generated.resources.memories_empty
import immichgallery.composeapp.generated.resources.memories_next_day
import immichgallery.composeapp.generated.resources.memories_previous_day
import immichgallery.composeapp.generated.resources.memories_today
import immichgallery.composeapp.generated.resources.retry
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

internal data class MemoryOverlaySourceIdentity(
    val requestGeneration: Long,
    val isPending: Boolean,
    val selectedMemoryId: String?,
    val owners: List<MemoryOverlayOwnerSource>
)

internal data class MemoryCoverTransition(
    val memoryId: String?,
    val transitionAssetId: String?,
    val hiddenAssetId: String?
) {
    fun forMemory(id: String): MemoryCoverTransition? = takeIf { id == memoryId }
}

internal sealed interface MemoryOverlaySourceResolution {
    data class Found(
        val memoryId: String,
        val assetIndex: Int
    ) : MemoryOverlaySourceResolution

    data object Pending : MemoryOverlaySourceResolution
    data object Absent : MemoryOverlaySourceResolution
}

internal fun resolveMemoryOverlaySource(
    source: MemoryOverlaySourceIdentity,
    assetId: String
): MemoryOverlaySourceResolution {
    val selectedOwner = source.owners.firstOrNull { it.memoryId == source.selectedMemoryId }
    val owner = if (selectedOwner != null) {
        selectedOwner.takeIf { it.assetIds.firstOrNull() == assetId }
    } else {
        source.owners.firstOrNull { it.assetIds.firstOrNull() == assetId }
    }
    if (owner != null) {
        return MemoryOverlaySourceResolution.Found(
            memoryId = owner.memoryId,
            assetIndex = 0
        )
    }
    return if (source.isPending) {
        MemoryOverlaySourceResolution.Pending
    } else {
        MemoryOverlaySourceResolution.Absent
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MemoriesScreen(
    onBack: () -> Unit,
    onPersonClick: (personId: String, personName: String) -> Unit = { _, _ -> },
    viewModel: MemoriesViewModel = koinViewModel(),
    onShowInTimeline: ((LocalDate) -> Unit)? = null
) {
    val windowLaunch = rememberSlideshowWindowLauncher(viewModel)
    val state by viewModel.state.collectAsState()
    // A restored cover and scroll position belong only to the day that supplied them.
    key(state.requestedDate) {
        MemoriesForDate(state, viewModel, windowLaunch, onBack, onPersonClick, onShowInTimeline)
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MemoriesForDate(
    state: MemoriesState,
    viewModel: MemoriesViewModel,
    windowLaunch: SlideshowWindowLaunch?,
    onBack: () -> Unit,
    onPersonClick: (String, String) -> Unit,
    onShowInTimeline: ((LocalDate) -> Unit)?
) {
    var restoredMemoryId by rememberSaveable { mutableStateOf<String?>(null) }
    val preferredMemoryId = restoredMemoryId ?: state.selectedMemoryId
    val selectedMemory = state.memories.firstOrNull { it.id == preferredMemoryId }
    val overlaySource = MemoryOverlaySourceIdentity(
        requestGeneration = state.activeRequestGeneration,
        isPending = state.isLoading || state.error != null,
        selectedMemoryId = preferredMemoryId,
        owners = state.overlayOwners
    )

    PhotoOverlayHost(
        initialIndexKey = overlaySource,
        returnTarget = PhotoOverlayReturnTarget.ORIGIN_ASSET,
        resolveInitialIndex = { assetId ->
            selectedMemory?.assets?.indexOfFirst { it.id == assetId }?.takeIf { it >= 0 }
        },
        resolveInitialIndexState = { assetId ->
            when (val resolution = resolveMemoryOverlaySource(overlaySource, assetId)) {
                is MemoryOverlaySourceResolution.Found -> {
                    restoredMemoryId = resolution.memoryId
                    if (resolution.memoryId != state.selectedMemoryId) {
                        viewModel.selectMemory(resolution.memoryId)
                    }
                    PhotoOverlayInitialIndexResolution.Found(
                        resolution.assetIndex
                    )
                }

                MemoryOverlaySourceResolution.Pending ->
                    PhotoOverlayInitialIndexResolution.Pending

                MemoryOverlaySourceResolution.Absent -> {
                    restoredMemoryId = null
                    PhotoOverlayInitialIndexResolution.Absent
                }
            }
        },
        content = { _, transitionAssetId, hiddenAssetId, onPhotoClick ->
            MemoriesContent(
                state = state,
                coverTransition = MemoryCoverTransition(preferredMemoryId, transitionAssetId, hiddenAssetId),
                onMemoryClick = { memory ->
                    restoredMemoryId = memory.id
                    viewModel.selectMemory(memory.id)
                    onPhotoClick(memory.cover.id)
                },
                onRetry = viewModel::retry,
                sharedTransitionScope = this
            )
        },
        overlay = { initialIndex, onDismissHost, onCurrentAssetChanged, onStlTransitionActiveChanged, sharedTransitionScope ->
            val memory = selectedMemory ?: return@PhotoOverlayHost
            StaticPhotoOverlay(
                windowLaunch = windowLaunch,
                slideshowWindowSource = SlideshowWindowSource.Snapshot(memory.assets.toList()),
                assets = memory.assets,
                initialIndex = initialIndex,
                apiKey = viewModel.apiKey,
                getAssetDetail = viewModel::getAssetDetail,
                getAssetStack = viewModel::getAssetStack,
                sharedElementAssetId = memory.cover.id,
                showPageIndicator = true,
                onPersonClick = onPersonClick,
                onDismiss = onDismissHost,
                onShowInTimeline = onShowInTimeline?.let { showDate ->
                    { date, currentAssetId ->
                        onDismissHost.dismiss(currentAssetId) { showDate(date) }
                    }
                },
                onCurrentAssetChanged = onCurrentAssetChanged,
                onStlTransitionActiveChanged = onStlTransitionActiveChanged,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = this
            )
        },
        chrome = { showOverlay ->
            AnimatedVisibility(
                visible = !showOverlay,
                enter = systemBarFadeIn,
                exit = systemBarFadeOut
            ) {
                Column {
                    DetailTopBar(
                        title = stringResource(Res.string.memories),
                        onBack = onBack,
                        trailingContent = {
                            TextButton(onClick = { viewModel.selectDate(null) }) {
                                Text(stringResource(Res.string.memories_today))
                            }
                        }
                    )
                    state.requestedDate?.let { date ->
                        MemoriesDateBar(date, viewModel::selectDate)
                    }
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoriesDateBar(date: LocalDate, onSelect: (LocalDate) -> Unit) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val previous = date.minus(1, DateTimeUnit.DAY)
    val next = date.plus(1, DateTimeUnit.DAY)
    Row(
        modifier = Modifier.fillMaxWidth()
            .height(Dimens.sectionHeaderHeight)
            .background(MaterialTheme.colorScheme.surface),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            enabled = previous.year in DatePickerDefaults.YearRange,
            onClick = { onSelect(previous) }
        ) {
            Icon(painterResource(Res.drawable.ic_back), stringResource(Res.string.memories_previous_day))
        }
        TextButton(
            onClick = { showPicker = true },
            modifier = Modifier.weight(1f, fill = false).width(Dimens.memoryDateWidth)
        ) {
            Text(
                stringResource(
                    Res.string.date_group_day,
                    date.day,
                    localizedMonthName(date.month.ordinal + 1),
                    date.year
                )
            )
        }
        IconButton(
            enabled = next.year in DatePickerDefaults.YearRange,
            onClick = { onSelect(next) }
        ) {
            Icon(painterResource(Res.drawable.ic_arrow_forward), stringResource(Res.string.memories_next_day))
        }
    }
    if (showPicker) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = dateToPickerMillis(date))
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedDateMillis != null,
                    onClick = {
                        picker.selectedDateMillis?.let { onSelect(dateFromPickerMillis(it)) }
                        showPicker = false
                    }
                ) { Text(stringResource(Res.string.done)) }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text(stringResource(Res.string.cancel)) }
            }
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DatePicker(state = picker)
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MemoriesContent(
    state: MemoriesState,
    coverTransition: MemoryCoverTransition,
    onMemoryClick: (Memory) -> Unit,
    onRetry: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentTopPadding = statusBarPadding + Dimens.topBarHeight + Dimens.sectionHeaderHeight

    when {
        state.isLoading -> MemoriesStatus(
            message = stringResource(Res.string.loading_memories),
            topPadding = contentTopPadding,
            loading = true
        )
        state.error != null -> MemoriesStatus(
            message = state.error.asText(),
            topPadding = contentTopPadding,
            loading = false,
            onRetry = onRetry
        )
        state.memories.isEmpty() -> MemoriesStatus(
            message = stringResource(Res.string.memories_empty),
            topPadding = contentTopPadding,
            loading = false
        )
        else -> {
            val listState = rememberLazyListState()
            ScrollbarOverlay(
                listState = listState,
                topPadding = contentTopPadding,
                bottomPadding = navigationBarPadding
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = Dimens.screenPadding,
                        end = Dimens.screenPadding,
                        top = contentTopPadding + Dimens.cardPadding,
                        bottom = navigationBarPadding + Dimens.cardPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(Dimens.largeSpacing)
                ) {
                    items(state.memories, key = Memory::id) { memory ->
                        val transition = coverTransition.forMemory(memory.id)
                        MemoryCard(
                            memory = memory,
                            onClick = { onMemoryClick(memory) },
                            sharedTransitionScope = sharedTransitionScope,
                            transitionAssetId = transition?.transitionAssetId,
                            hiddenAssetId = transition?.hiddenAssetId
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MemoryCard(
    memory: Memory,
    onClick: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?,
    transitionAssetId: String?,
    hiddenAssetId: String?
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(Dimens.memoryCardHeight)
    ) {
        Box(Modifier.fillMaxSize()) {
            ThumbnailCell(
                asset = memory.cover,
                onClick = onClick,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                sharedTransitionScope = sharedTransitionScope,
                transitionAssetId = transitionAssetId,
                hiddenAssetId = hiddenAssetId
            )
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(Dimens.cardPadding),
                color = Color.Black.copy(alpha = 0.65f),
                contentColor = Color.White,
                shape = MaterialTheme.shapes.small
            ) {
                Column(modifier = Modifier.padding(Dimens.cardPadding)) {
                    Text(
                        text = memory.year.toString(),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = stringResource(Res.string.items_count, memory.assets.size),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoriesStatus(
    message: String,
    topPadding: androidx.compose.ui.unit.Dp,
    loading: Boolean,
    onRetry: (() -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)
        ) {
            if (loading) CircularProgressIndicator()
            Text(
                text = message,
                color = if (onRetry == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            if (onRetry != null) {
                Button(onClick = onRetry) {
                    Text(stringResource(Res.string.retry))
                }
            }
        }
    }
}
