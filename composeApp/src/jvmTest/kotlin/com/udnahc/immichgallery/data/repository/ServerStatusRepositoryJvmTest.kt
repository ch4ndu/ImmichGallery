package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.test.TestSettings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerStatusRepositoryJvmTest {
    @Test
    fun resumePingsOnceAndLateSuccessCannotUndoARealFailure() = runTest {
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "key")
        }
        val calls = AtomicInteger()
        val pingStarted = CompletableDeferred<Unit>()
        val releasePing = CompletableDeferred<Unit>()
        val lateResponse = CompletableDeferred<Unit>()
        val client = HttpClientFactory.create(MockEngine {
            when (calls.incrementAndGet()) {
                2 -> withContext(NonCancellable) {
                    pingStarted.complete(Unit)
                    releasePing.await()
                    lateResponse.complete(Unit)
                }
                3 -> return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
            }
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val status = ServerStatusRepository(ImmichApiService(client, config))
        val parent = Job()
        val scope = CoroutineScope(parent)
        try {
            status.startMonitoring(scope)
            status.isOnline.first { it }
            status.pauseMonitoring()
            parent.children.forEach { it.join() }
            assertTrue(parent.children.none())
            assertTrue(status.isOnline.value)

            status.startMonitoring(scope)
            pingStarted.await()
            val pending = parent.children.single()
            status.pauseMonitoring()
            assertTrue(pending.isCancelled)
            assertTrue(status.isOnline.value)

            status.startMonitoring(scope)
            status.startMonitoring(scope)
            status.isOnline.first { !it }
            assertEquals(1, parent.children.count { it.isActive })
            releasePing.complete(Unit)
            lateResponse.await()
            pending.join()
            assertFalse(status.isOnline.value)
            assertEquals(3, calls.get())
        } finally {
            releasePing.complete(Unit)
            status.stopMonitoring()
            parent.cancel()
            client.close()
        }
    }
}
