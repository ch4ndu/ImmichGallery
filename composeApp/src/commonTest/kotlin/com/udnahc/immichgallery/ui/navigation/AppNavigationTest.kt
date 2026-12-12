package com.udnahc.immichgallery.ui.navigation

import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.ThumbnailSizesRepository
import com.udnahc.immichgallery.domain.action.auth.EnsureLocalNetworkAccessAction
import com.udnahc.immichgallery.domain.action.auth.LocalNetworkAccessController
import com.udnahc.immichgallery.domain.action.auth.LocalNetworkAccessResult
import com.udnahc.immichgallery.domain.action.auth.RunSessionOperationAction
import com.udnahc.immichgallery.domain.usecase.auth.GetLoginStatusUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetThumbnailSizesUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetServerUrlUseCase
import com.udnahc.immichgallery.test.TestSettings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppNavigationTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun consumingDeniedStartupMessageKeepsAdmissionGatedThroughLoginAndLogout() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = HttpClientFactory.create(MockEngine { respond("{}") })
        Dispatchers.setMain(dispatcher)
        try {
            val config = ServerConfigRepository(TestSettings()).apply { replaceSession("http://immich.local", "key") }
            val sizes = ThumbnailSizesViewModel(GetThumbnailSizesUseCase(
                ThumbnailSizesRepository(ImmichApiService(client, config)), RunSessionOperationAction(SessionStateRepository())
            ))
            val startup = AppStartupViewModel(
                GetLoginStatusUseCase(config), GetServerUrlUseCase(config),
                EnsureLocalNetworkAccessAction(object : LocalNetworkAccessController {
                    override suspend fun ensureAccess(serverUrl: String) = LocalNetworkAccessResult.Denied
                    override fun openAppSettings() = Unit
                }), dispatcher
            )
            advanceUntilIdle()
            assertEquals(AppStartupDestination.Login, startup.state.value.destination)
            assertTrue(startup.state.value.showLocalNetworkPermissionMessage)
            startup.consumeLocalNetworkPermissionMessage()
            assertFalse(startup.state.value.showLocalNetworkPermissionMessage)
            assertFalse(startup.state.value.allowsThumbnailAdmission(sizes.loginConfirmed))
            assertNull(sizes.session.value)

            sizes.confirmLogin()
            val requests = ViewerTimelineDateRequests(initiallyActive = false)
            fun admit(current: ViewerTimelineDateRequests, acceptsNavigation: Boolean = true) {
                val allowed = startup.state.value.allowsThumbnailAdmission(sizes.loginConfirmed)
                updateGalleryAdmission(sizes, current, allowed, acceptsNavigation)
            }
            admit(requests)
            val original = assertNotNull(sizes.session.value)
            requests.endSession()
            val restored = ViewerTimelineDateRequests(initiallyActive = false)
            admit(restored)
            assertEquals(original.admission, sizes.session.value?.admission)
            val epoch = restored.sessionEpoch
            val date = LocalDate(2024, 3, 10)
            assertTrue(restored.submit(date, epoch))
            val pending = assertNotNull(restored.pending)
            admit(restored)
            assertTrue(restored.isCurrent(pending.id))

            admit(restored, acceptsNavigation = false)
            assertNull(restored.pending)
            assertNull(sizes.session.value)
            admit(restored)
            assertFalse(restored.submit(date, epoch))
            assertTrue(restored.submit(date, restored.sessionEpoch))

            config.clear()
            updateGalleryAdmission(sizes, restored, galleryAllowed = false, acceptsNavigation = false)
            assertNull(sizes.session.value)
            assertNull(restored.pending)
            assertFalse(startup.state.value.allowsThumbnailAdmission(sizes.loginConfirmed))
            assertFalse(startup.state.value.showLocalNetworkPermissionMessage)
        } finally {
            client.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun currentPersonDoesNotPushAnIdenticalRoute() {
        assertFalse(shouldNavigateToPersonDetail("person-a", "person-a"))
        assertTrue(shouldNavigateToPersonDetail("person-a", "person-b"))
    }
}
