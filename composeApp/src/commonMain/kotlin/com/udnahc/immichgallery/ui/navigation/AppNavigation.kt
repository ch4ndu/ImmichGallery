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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val isMainRoot = destination?.hasRoute(MainRoute::class) == true
    val dateRequests = remember { ViewerTimelineDateRequests(initiallyActive = startDestination == MainRoute) }
    val requestEpoch = dateRequests.sessionEpoch
    val showInTimeline: (LocalDate) -> Unit = remember(dateRequests, navController, requestEpoch) {
        { date ->
            showViewerDateInTimeline(navController, dateRequests, requestEpoch, date)
        }
    }
    DisposableEffect(dateRequests) {
        onDispose { dateRequests.endSession() }
    }
    log.d { "AppNavigation: startDestination=<redacted>" }

    val isLogin = destination?.hasRoute(LoginRoute::class) == true
    val isAuthenticatedRoute = isMainRoot ||
        destination?.hasRoute(AlbumDetailRoute::class) == true ||
        destination?.hasRoute(PersonDetailRoute::class) == true ||
        destination?.hasRoute(FavoritesRoute::class) == true ||
        destination?.hasRoute(MemoriesRoute::class) == true
    val mainEntry = remember(rootEntry) {
        if (!isAuthenticatedRoute) null else try {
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
    val canAdmit = isAuthenticatedRoute && mainState?.acceptsNavigation != false && isLoggedIn() &&
        startupState.allowsThumbnailAdmission(thumbnailSizes.loginConfirmed)

    val session by thumbnailSizes.session.collectAsState()
    LaunchedEffect(rootEntry, canAdmit, session == null, thumbnailSizes) {
        if (rootEntry == null || navController.currentBackStackEntry != rootEntry) return@LaunchedEffect
        when {
            isLogin -> thumbnailSizes.endSession()
            // Check the live value as logout starts before its next collected UI frame.
            canAdmit && mainViewModel?.screenState?.value?.acceptsNavigation != false ->
                thumbnailSizes.admit()
            else -> thumbnailSizes.suspendAdmission()
        }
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
    val permissions = admitted?.let { active ->
        key(active.admission) {
            produceState<CropPermissions?>(null) {
                value = withContext(Dispatchers.IO) { access(active.ownerEpoch) }
            }.value
        }
    }
    val environment = if (admitted != null && edits != null) {
        ThumbnailEnvironment(admitted.ownerEpoch, SingletonImageLoader.get(context), admitted.sizes, edits)
    } else ThumbnailEnvironment(ownerEpoch = null, loader = null)
    val tools = remember(admitted?.admission, permissions, load, save) {
        if (admitted == null) null else CropTools(permissions, load::invoke, save::invoke, save::refresh)
    }
    CompositionLocalProvider(LocalThumbnailEnvironment provides environment, LocalCropTools provides tools) {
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
                        dateRequests.beginSession()
                        navController.navigate(MainRoute) {
                            popUpTo<LoginRoute> { inclusive = true }
                        }
                    }
                )
            }
            composable<MainRoute> {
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
                        thumbnailSizes.suspendAdmission()
                        dateRequests.endSession()
                    },
                    onLogoutFailed = dateRequests::beginSession,
                    onLogout = {
                        thumbnailSizes.endSession()
                        dateRequests.endSession()
                        navController.navigate(LoginRoute) {
                            popUpTo<MainRoute> { inclusive = true }
                        }
                    }
                )
            }
            composable<AlbumDetailRoute> { backStackEntry ->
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
            composable<PersonDetailRoute> { backStackEntry ->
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
            composable<FavoritesRoute> {
                FavoritesScreen(
                    onShowInTimeline = showInTimeline,
                    onBack = { navController.popBackStack() },
                    onPersonClick = { personId, personName ->
                        navController.navigate(PersonDetailRoute(personId, personName))
                    }
                )
            }
            composable<MemoriesRoute> {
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

internal fun shouldNavigateToPersonDetail(
    currentPersonId: String,
    selectedPersonId: String
): Boolean = currentPersonId != selectedPersonId
