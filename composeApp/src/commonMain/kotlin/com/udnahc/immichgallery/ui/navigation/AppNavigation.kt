package com.udnahc.immichgallery.ui.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.navigation.NavDestination.Companion.hasRoute
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import com.udnahc.immichgallery.domain.action.asset.SaveAssetCropAction
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.CropPermissions
import com.udnahc.immichgallery.domain.usecase.asset.GetCropEditorDataUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetCropPermissionsUseCase
import com.udnahc.immichgallery.domain.usecase.asset.ObserveAssetEditsUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetLoginStatusUseCase
import com.udnahc.immichgallery.ui.screen.crop.CropTools
import com.udnahc.immichgallery.ui.screen.crop.LocalCropTools
import com.udnahc.immichgallery.ui.screen.crop.RefreshPendingCrops
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import com.udnahc.immichgallery.ui.component.LocalThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.ThumbnailEnvironment
import com.udnahc.immichgallery.ui.screen.album.AlbumDetailScreen
import com.udnahc.immichgallery.ui.screen.favorites.FavoritesScreen
import com.udnahc.immichgallery.ui.screen.login.LoginScreen
import com.udnahc.immichgallery.ui.screen.memories.MemoriesScreen
import com.udnahc.immichgallery.ui.screen.people.PersonDetailScreen
import kotlinx.datetime.LocalDate
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.lighthousegames.logging.logging

private val log = logging("AppNavigation")

@Composable
fun AppNavigation() {
    val viewModel: AppStartupViewModel = koinViewModel()
    val state by viewModel.state.collectAsState()
    val thumbnailSizes: ThumbnailSizesViewModel = koinViewModel()

    if (state.destination == AppStartupDestination.Loading) {
        AppNavigationLoading()
    } else {
        AppNavigationHost(
            startDestination = if (state.destination == AppStartupDestination.Login) LoginRoute else MainRoute,
            thumbnailSizes = thumbnailSizes,
            startupState = state,
            onPermissionMessageShown = viewModel::consumeLocalNetworkPermissionMessage
        )
    }
}

@Composable
private fun AppNavigationLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun AppNavigationHost(
    startDestination: Any,
    thumbnailSizes: ThumbnailSizesViewModel,
    startupState: AppStartupState,
    onPermissionMessageShown: () -> Unit
) {
    // A retained navigation graph must read the current delivery flag on each visit to Login.
    val showPermissionMessage by rememberUpdatedState(startupState.showLocalNetworkPermissionMessage)
    val navController = rememberNavController()
    val rootEntry by navController.currentBackStackEntryAsState()
    val destination = rootEntry?.destination
    val isMainRoot by rememberUpdatedState(destination?.hasRoute(MainRoute::class) == true)
    val dateRequests = remember { ViewerTimelineDateRequests(initiallyActive = false) }
    val requestEpoch = dateRequests.sessionEpoch
    val showInTimeline by rememberUpdatedState<(LocalDate) -> Unit> { date ->
        showViewerDateInTimeline(navController, dateRequests, requestEpoch, date)
    }
    DisposableEffect(dateRequests) {
        onDispose { dateRequests.endSession() }
    }
    log.d { "AppNavigation: startDestination=<redacted>" }

    val startupAllowed = startupState.allowsThumbnailAdmission(thumbnailSizes.loginConfirmed)
    val mainEntry = remember(rootEntry, startupAllowed) {
        if (!startupAllowed || !rootEntry.isGalleryRoute()) null else try {
            navController.getBackStackEntry<MainRoute>()
        } catch (_: IllegalArgumentException) {
            // A restored detail can be current before Main is in the back stack.
            null
        }
    }
    val mainViewModel = if (mainEntry != null) {
        koinViewModel<MainScreenViewModel>(viewModelStoreOwner = mainEntry)
    } else null
    val mainState = mainViewModel?.screenState?.collectAsState()?.value
    val isLoggedIn: GetLoginStatusUseCase = koinInject()
    // Configuration may be transiently empty until an in-progress logout rolls back.
    val loggingOut = mainViewModel?.screenState?.value?.isLoggingOut == true
    val galleryAllowed = rememberGalleryAccess(
        navController, rootEntry, startupAllowed && (loggingOut || isLoggedIn())
    )
    val canAdmit = galleryAllowed.value && !loggingOut && mainState?.acceptsNavigation != false

    val session by thumbnailSizes.session.collectAsState()
    LaunchedEffect(rootEntry, galleryAllowed.value, canAdmit, session == null, thumbnailSizes) {
        if (rootEntry == null || navController.currentBackStackEntry != rootEntry) return@LaunchedEffect
        // Check the live value as logout starts before its next collected UI frame.
        updateGalleryAdmission(
            thumbnailSizes, dateRequests, galleryAllowed.value,
            canAdmit && mainViewModel?.screenState?.value?.acceptsNavigation != false
        )
    }

    val context = LocalPlatformContext.current
    val admitted = session?.takeIf { canAdmit }
    val observe: ObserveAssetEditsUseCase = koinInject()
    val access: GetCropPermissionsUseCase = koinInject()
    val load: GetCropEditorDataUseCase = koinInject()
    val save: SaveAssetCropAction = koinInject()
    // Scope restoration to admission without remounting the navigation graph.
    val edits: Map<String, AssetEditState>? = admitted?.let { active ->
        key(active.admission) {
            remember(active.admission) { observe(active.ownerEpoch) }.collectAsState(initial = null).value
        }
    }
    val tools = admitted?.let { active ->
        val online = mainViewModel?.isServerOnline
        key(active.admission, online) {
            fun cropTools(permissions: CropPermissions?, pending: Boolean) = CropTools(
                permissions, load::invoke, save::invoke, save::refresh, active.ownerEpoch, pending
            )
            // A fresh lookup during recreation has not yet denied the retained editor.
            produceState(cropTools(null, pending = true), access, load, save) {
                val permissions = withContext(Dispatchers.IO) {
                    if (online == null) access(active.ownerEpoch)
                    else access.awaitPermissions(active.ownerEpoch, online)
                }
                value = cropTools(permissions, pending = false)
            }.value
        }
    }
    val environment = if (admitted != null && edits != null) {
        ThumbnailEnvironment(admitted.ownerEpoch, SingletonImageLoader.get(context), admitted.sizes, edits)
    } else ThumbnailEnvironment(ownerEpoch = null, loader = null)
    CompositionLocalProvider(LocalThumbnailEnvironment provides environment, LocalCropTools provides tools) {
        RefreshPendingCrops(online = mainViewModel?.isServerOnline?.collectAsState()?.value == true)
        NavHost(
            navController = navController,
            startDestination = startDestination,
            enterTransition = { fadeIn() },
            exitTransition = { fadeOut() },
            popEnterTransition = { fadeIn() },
            popExitTransition = { fadeOut() }
        ) {
            composable<LoginRoute> {
                LoginScreen(
                    showLocalNetworkPermissionMessage = showPermissionMessage,
                    onPermissionMessageShown = onPermissionMessageShown,
                    onLoginSuccess = {
                        thumbnailSizes.confirmLogin()
                        navController.navigate(MainRoute) {
                            popUpTo<LoginRoute> { inclusive = true }
                        }
                    }
                )
            }
            galleryDestination<MainRoute>(galleryAllowed) {
                MainScreen(
                    onAlbumClick = { albumId ->
                        navController.navigate(AlbumDetailRoute(albumId))
                    },
                    onPersonClick = { personId, personName ->
                        navController.navigate(PersonDetailRoute(personId, personName))
                    },
                    onFavoritesClick = { navController.navigate(FavoritesRoute) },
                    onMemoriesClick = { navController.navigate(MemoriesRoute) },
                    viewerDateRequest = dateRequests.pending.takeIf { isMainRoot },
                    onViewerDateRequestHandled = dateRequests::acknowledge,
                    isViewerDateRequestCurrent = dateRequests::isCurrent,
                    onShowInTimeline = showInTimeline,
                    onLogoutStarted = {
                        updateGalleryAdmission(
                            thumbnailSizes, dateRequests, galleryAllowed = true, acceptsNavigation = false
                        )
                    },
                    onLogout = {
                        updateGalleryAdmission(
                            thumbnailSizes, dateRequests, galleryAllowed = false, acceptsNavigation = false
                        )
                        navController.returnToLogin()
                    }
                )
            }
            galleryDestination<AlbumDetailRoute>(galleryAllowed) { backStackEntry ->
                val route = backStackEntry.toRoute<AlbumDetailRoute>()
                AlbumDetailScreen(
                    albumId = route.albumId,
                    onShowInTimeline = showInTimeline,
                    onBack = { navController.popBackStack() },
                    onPersonClick = { personId, personName ->
                        navController.navigate(PersonDetailRoute(personId, personName))
                    },
                )
            }
            galleryDestination<PersonDetailRoute>(galleryAllowed) { backStackEntry ->
                val route = backStackEntry.toRoute<PersonDetailRoute>()
                PersonDetailScreen(
                    personId = route.personId,
                    personName = route.personName,
                    onShowInTimeline = showInTimeline,
                    onBack = { navController.popBackStack() },
                    onPersonClick = { personId, personName ->
                        if (shouldNavigateToPersonDetail(route.personId, personId)) {
                            navController.navigate(PersonDetailRoute(personId, personName))
                        }
                    },
                )
            }
            galleryDestination<FavoritesRoute>(galleryAllowed) {
                FavoritesScreen(
                    onShowInTimeline = showInTimeline,
                    onBack = { navController.popBackStack() },
                    onPersonClick = { personId, personName ->
                        navController.navigate(PersonDetailRoute(personId, personName))
                    }
                )
            }
            galleryDestination<MemoriesRoute>(galleryAllowed) {
                MemoriesScreen(
                    onShowInTimeline = showInTimeline,
                    onBack = { navController.popBackStack() },
                    onPersonClick = { personId, personName ->
                        navController.navigate(PersonDetailRoute(personId, personName))
                    }
                )
            }
        }
    }
}

internal fun updateGalleryAdmission(
    thumbnailSizes: ThumbnailSizesViewModel,
    dateRequests: ViewerTimelineDateRequests,
    galleryAllowed: Boolean,
    acceptsNavigation: Boolean
) {
    if (galleryAllowed && acceptsNavigation) {
        thumbnailSizes.admit()
        thumbnailSizes.session.value?.let { dateRequests.beginSession(it.admission) }
    } else {
        dateRequests.endSession()
        if (galleryAllowed) thumbnailSizes.suspendAdmission() else thumbnailSizes.endSession()
    }
}

private fun NavBackStackEntry?.isGalleryRoute() =
    this != null && !destination.hasRoute(LoginRoute::class)

@Composable
internal fun rememberGalleryAccess(
    navController: NavHostController,
    entry: NavBackStackEntry?,
    allowed: Boolean
): State<Boolean> {
    val isGallery = entry.isGalleryRoute()
    LaunchedEffect(entry, allowed) {
        if (isGallery && !allowed && navController.currentBackStackEntry == entry) navController.returnToLogin()
    }
    // NavHost can restore a protected entry before the root collector sees it.
    // Redirecting alone would compose that entry for one frame.
    return rememberUpdatedState(isGallery && allowed)
}

internal inline fun <reified T : Any> NavGraphBuilder.galleryDestination(
    allowed: State<Boolean>,
    crossinline content: @Composable (NavBackStackEntry) -> Unit
) {
    composable<T> { entry ->
        if (allowed.value) content(entry)
    }
}

private fun NavHostController.returnToLogin() {
    navigate(LoginRoute) {
        popUpTo(graph.id) { inclusive = true }
    }
}

internal fun shouldNavigateToPersonDetail(
    currentPersonId: String,
    selectedPersonId: String
): Boolean = currentPersonId != selectedPersonId
