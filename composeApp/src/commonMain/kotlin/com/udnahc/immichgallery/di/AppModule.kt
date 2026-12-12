package com.udnahc.immichgallery.di

import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.data.remote.createHttpClientEngine
import com.udnahc.immichgallery.data.repository.AlbumRepository
import com.udnahc.immichgallery.data.repository.AssetEditsEnricher
import com.udnahc.immichgallery.data.repository.AssetRepository
import com.udnahc.immichgallery.data.repository.AuthRepository
import com.udnahc.immichgallery.data.repository.DetailMosaicCacheRepository
import com.udnahc.immichgallery.data.repository.MemoryRepository
import com.udnahc.immichgallery.data.repository.PeopleRepository
import com.udnahc.immichgallery.data.repository.SearchRepository
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.ServerStatusRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.ThumbnailSizesRepository
import com.udnahc.immichgallery.data.repository.TimelineMosaicCacheRepository
import com.udnahc.immichgallery.data.repository.TimelineRepository
import com.udnahc.immichgallery.domain.action.asset.SaveAssetCropAction
import com.udnahc.immichgallery.domain.action.auth.ClearServerConfigAction
import com.udnahc.immichgallery.domain.action.auth.EnsureLocalNetworkAccessAction
import com.udnahc.immichgallery.domain.action.auth.MonitorServerStatusAction
import com.udnahc.immichgallery.domain.action.auth.OpenLocalNetworkSettingsAction
import com.udnahc.immichgallery.domain.action.auth.ReplaceServerSessionAction
import com.udnahc.immichgallery.domain.action.auth.RunSessionOperationAction
import com.udnahc.immichgallery.domain.action.auth.ServerScopedImageCache
import com.udnahc.immichgallery.domain.action.auth.ServerScopedStateClearer
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.action.auth.StopServerStatusMonitoringAction
import com.udnahc.immichgallery.domain.action.detail.ClearDetailMosaicCacheAction
import com.udnahc.immichgallery.domain.action.detail.UpsertDetailMosaicArtifactsAction
import com.udnahc.immichgallery.domain.action.settings.SetTargetRowHeightAction
import com.udnahc.immichgallery.domain.action.settings.SetTimelineGroupSizeAction
import com.udnahc.immichgallery.domain.action.settings.SetViewConfigAction
import com.udnahc.immichgallery.domain.action.settings.SetSlideshowConfigAction
import com.udnahc.immichgallery.domain.action.timeline.LoadBucketAssetsAction
import com.udnahc.immichgallery.domain.action.timeline.PrepareTimelineMosaicCacheAction
import com.udnahc.immichgallery.domain.action.timeline.RepairTimelineMosaicCacheAction
import com.udnahc.immichgallery.domain.action.timeline.SyncAllTimelineAssetsAction
import com.udnahc.immichgallery.domain.action.timeline.TimelineBucketSnapshotReader
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncAction
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncCoordinator
import com.udnahc.immichgallery.domain.model.TimelineMosaicArtifactBuilder
import com.udnahc.immichgallery.domain.usecase.album.GetAlbumDetailUseCase
import com.udnahc.immichgallery.domain.usecase.album.GetAlbumsUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetDetailUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetStackUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetCropEditorDataUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetCropPermissionsUseCase
import com.udnahc.immichgallery.domain.usecase.asset.ObserveAssetEditsUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetApiKeyUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetCurrentUserUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetLoginStatusUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetServerUrlUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetServerStatusUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetThumbnailSizesUseCase
import com.udnahc.immichgallery.domain.usecase.auth.ValidateServerUseCase
import com.udnahc.immichgallery.domain.usecase.detail.GetDetailMosaicArtifactsUseCase
import com.udnahc.immichgallery.domain.usecase.memory.GetMemoriesForDateUseCase
import com.udnahc.immichgallery.domain.usecase.people.GetPeopleUseCase
import com.udnahc.immichgallery.domain.usecase.people.GetPersonAssetsPageUseCase
import com.udnahc.immichgallery.domain.usecase.people.GetPersonAssetsUseCase
import com.udnahc.immichgallery.domain.usecase.search.GetFavoriteAssetsUseCase
import com.udnahc.immichgallery.domain.usecase.search.GetSearchCapabilitiesUseCase
import com.udnahc.immichgallery.domain.usecase.search.GetSearchSuggestionsUseCase
import com.udnahc.immichgallery.domain.usecase.search.GetSearchTagsUseCase
import com.udnahc.immichgallery.domain.usecase.search.SearchAssetsUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetTargetRowHeightUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetTimelineGroupSizeUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetViewConfigUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetSlideshowConfigUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetAssetFileNameUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetBucketAssetsUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineBucketsUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineMosaicCacheStatusUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineMosaicSkeletonUseCase
import com.udnahc.immichgallery.ui.navigation.MainScreenViewModel
import com.udnahc.immichgallery.ui.component.ViewerPreferencesViewModel
import com.udnahc.immichgallery.ui.navigation.AppStartupViewModel
import com.udnahc.immichgallery.ui.navigation.ThumbnailSizesViewModel
import com.udnahc.immichgallery.ui.screen.album.AlbumDetailViewModel
import com.udnahc.immichgallery.ui.screen.album.AlbumListViewModel
import com.udnahc.immichgallery.ui.screen.favorites.FavoritesViewModel
import com.udnahc.immichgallery.ui.screen.login.LoginViewModel
import com.udnahc.immichgallery.ui.screen.memories.MemoriesViewModel
import com.udnahc.immichgallery.ui.screen.people.PeopleViewModel
import com.udnahc.immichgallery.ui.screen.people.PersonDetailViewModel
import com.udnahc.immichgallery.ui.screen.search.SearchViewModel
import com.udnahc.immichgallery.ui.screen.timeline.TimelineViewModel
import com.udnahc.immichgallery.ui.screen.timeline.TimelineOverlayCoordinator
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import com.udnahc.immichgallery.ui.util.TimelineMosaicDispatcherProvider
import org.koin.core.module.dsl.viewModel
import org.koin.core.scope.Scope
import org.koin.dsl.module

private fun Scope.currentAssetEdits() =
    get<ObserveAssetEditsUseCase>()(get<SessionOperationRunner>().ownerEpochSnapshot())

val sharedModule = module {
    // Settings are platform-provided so JVM can use an application-owned node.
    single { ServerConfigRepository(get()) }
    single { SessionStateRepository() }
    single<SessionOperationRunner> { RunSessionOperationAction(get()) }
    single { createCoilImageCacheController() }
    single<ServerScopedImageCache> { get<CoilImageCacheController<ManagedImageLoader>>() }
    single { MosaicConfigPreparationCoordinator() }
    single { MosaicWorkScheduler() }
    single { SyncActivityTracker(get()) }
    factory { TimelineMosaicDispatcherProvider() }
    factory {
        TimelineOverlayCoordinator(
            getApiKeyUseCase = get(),
            getAssetFileNameUseCase = get(),
            getAssetDetailUseCase = get(),
            getAssetStackUseCase = get()
        )
    }

    // Networking
    single { createHttpClientEngine() }
    single { HttpClientFactory.create(get()) }
    single { ImmichApiService(get(), get()) }

    // Repositories
    single { AuthRepository(get()) }
    single { ThumbnailSizesRepository(get()) }
    factory { GetThumbnailSizesUseCase(get(), get()) }
    single { AssetEditsEnricher(get()) }
    single { TimelineRepository(get<AppDatabase>(), get(), get(), get(), get(), get(), get(), get()) }
    single { TimelineMosaicCacheRepository(get<AppDatabase>(), get(), get(), get(), get()) }
    single { AlbumRepository(get<AppDatabase>(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { PeopleRepository(get<AppDatabase>(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { SearchRepository(get()) }
    single { MemoryRepository(get()) }
    single { ServerStatusRepository(get()) }
    single { AssetRepository(get(), get<AppDatabase>(), get(), get()) }
    single { DetailMosaicCacheRepository(get(), get()) }
    single {
        ServerScopedStateClearer(
            timelineRepository = get(),
            albumRepository = get(),
            peopleRepository = get(),
            assetRepository = get(),
            detailMosaicCacheRepository = get(),
            timelineMosaicCacheRepository = get(),
            serverStatusRepository = get(),
            apiService = get()
        )
    }
    single { TimelineMosaicArtifactBuilder() }
    single { TimelineBucketSnapshotReader(get()) }

    factory { com.udnahc.immichgallery.domain.usecase.slideshow.GetSlideshowCollectionUseCase(get(), get(), get(), get(), get()) }

    // UseCases
    factory { ValidateServerUseCase(get()) }
    factory { GetLoginStatusUseCase(get()) }
    factory { GetServerUrlUseCase(get()) }
    factory { GetApiKeyUseCase(get()) }
    factory { GetCurrentUserUseCase(get()) }
    factory { GetServerStatusUseCase(get()) }
    factory { GetTimelineBucketsUseCase(get()) }
    factory { GetBucketAssetsUseCase(get()) }
    factory { GetAssetFileNameUseCase(get()) }
    factory { GetTimelineMosaicSkeletonUseCase(get()) }
    factory { GetTimelineMosaicCacheStatusUseCase(get()) }
    factory { GetAssetDetailUseCase(get()) }
    factory { GetAssetStackUseCase(get()) }
    factory { GetCropPermissionsUseCase(get()) }
    factory { GetCropEditorDataUseCase(get()) }
    factory { ObserveAssetEditsUseCase(get()) }
    factory { SaveAssetCropAction(get()) }
    factory { GetAlbumsUseCase(get()) }
    factory { GetAlbumDetailUseCase(get()) }
    factory { GetPeopleUseCase(get()) }
    factory { GetPersonAssetsUseCase(get()) }
    factory { GetPersonAssetsPageUseCase(get()) }
    factory { SearchAssetsUseCase(get(), get()) }
    factory { GetSearchCapabilitiesUseCase(get()) }
    factory { GetSearchTagsUseCase(repository = get<SearchRepository>()) }
    factory { GetSearchSuggestionsUseCase(repository = get<SearchRepository>()) }
    factory {
        GetFavoriteAssetsUseCase(
            repository = get<SearchRepository>(),
            serverConfigRepository = get<ServerConfigRepository>()
        )
    }
    factory {
        GetMemoriesForDateUseCase(
            repository = get<MemoryRepository>(),
            serverConfigRepository = get<ServerConfigRepository>()
        )
    }
    factory { GetTimelineGroupSizeUseCase(get()) }
    factory { GetTargetRowHeightUseCase(get()) }
    factory { GetViewConfigUseCase(get()) }
    factory { GetSlideshowConfigUseCase(get()) }
    factory { GetDetailMosaicArtifactsUseCase(get()) }

    // Actions
    factory { ReplaceServerSessionAction(get(), get(), get(), get()) }
    factory { EnsureLocalNetworkAccessAction(get()) }
    factory { OpenLocalNetworkSettingsAction(get()) }
    factory {
        ClearServerConfigAction(
            serverConfigRepository = get(),
            sessionStateRepository = get(),
            serverScopedImageCache = get(),
            serverScopedStateClearer = get()
        )
    }
    factory { MonitorServerStatusAction(get()) }
    factory { StopServerStatusMonitoringAction(get()) }
    factory { LoadBucketAssetsAction(get(), get()) }
    factory { SyncAllTimelineAssetsAction(get(), get()) }
    factory {
        PrepareTimelineMosaicCacheAction(
            repository = get(),
            snapshotReader = get(),
            artifactBuilder = get(),
            sessionStateRepository = get()
        )
    }
    factory {
        RepairTimelineMosaicCacheAction(
            repository = get(),
            snapshotReader = get(),
            artifactBuilder = get(),
            sessionStateRepository = get()
        )
    }
    factory {
        TimelineManualSyncAction(
            getTimelineBucketsUseCase = get(),
            syncAllTimelineAssetsAction = get(),
            prepareTimelineMosaicCacheAction = get(),
            sessionStateRepository = get()
        )
    }
    single { TimelineManualSyncCoordinator(get(), get(), get()) }
    factory { SetTimelineGroupSizeAction(get()) }
    factory { SetTargetRowHeightAction(get()) }
    factory { SetViewConfigAction(get()) }
    factory { SetSlideshowConfigAction(get()) }
    factory { UpsertDetailMosaicArtifactsAction(get(), get()) }
    factory { ClearDetailMosaicCacheAction(get()) }

    viewModel { com.udnahc.immichgallery.ui.screen.slideshow.SlideshowWindowViewModel(get(), get(), get(), get(), get(), get(), get()) }

    // ViewModels
    viewModel { ViewerPreferencesViewModel(get(), get()) }
    viewModel { LoginViewModel(get(), get(), get(), get(), get(), get()) }
    viewModel { AppStartupViewModel(get(), get(), get()) }
    viewModel { ThumbnailSizesViewModel(get()) }
    viewModel { MainScreenViewModel(get(), get(), get(), get(), get(), get(), get(), get()) }
    viewModel {
        TimelineViewModel(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get()
        )
    }
    viewModel { AlbumListViewModel(get(), get()) }
    viewModel { params ->
        AlbumDetailViewModel(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            albumId = params.get(),
            sessionOperationRunner = get()
        )
    }
    viewModel { PeopleViewModel(get(), get()) }
    viewModel { params ->
        PersonDetailViewModel(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            personId = params.get(),
            sessionOperationRunner = get()
        )
    }
    viewModel {
        SearchViewModel(
            searchAssetsUseCase = get(),
            getSearchCapabilitiesUseCase = get(),
            getSearchTagsUseCase = get(),
            getSearchSuggestionsUseCase = get(),
            getPeopleUseCase = get(),
            getAlbumsUseCase = get(),
            getApiKeyUseCase = get(),
            getAssetDetailUseCase = get(),
            getAssetStackUseCase = get(),
            getTargetRowHeightUseCase = get(),
            setTargetRowHeightAction = get()
        ).also { it.observeEdits(currentAssetEdits()) }
    }
    viewModel {
        FavoritesViewModel(get(), get(), get(), get(), get(), get(), get()).also {
            it.observeEdits(currentAssetEdits())
        }
    }
    viewModel {
        MemoriesViewModel(get(), get(), get(), get()).also {
            it.observeEdits(currentAssetEdits())
        }
    }
}
