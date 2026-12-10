package com.udnahc.immichgallery.ui.util

import java.util.Collections
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenWakeLockJvmTest {
    @Test
    fun handlesAreIdempotentAndShareOneBalancedBackend() {
        val backend = RecordingWakeInhibitor()
        val manager = DesktopWakeInhibitionManager { backend }
        val first = JvmScreenWakeLock(manager)
        val second = JvmScreenWakeLock(manager)

        second.release()
        first.acquire()
        first.acquire()
        second.acquire()
        first.release()
        first.release()
        first.acquire() // The second owner still holds the original lease.
        second.release()
        first.release()
        first.acquire()
        manager.shutdown()
        assertEquals(2, backend.starts)
        assertEquals(1, backend.stops)
        assertEquals(1, backend.closes)

        first.release()
        first.acquire()
        assertEquals(2, backend.starts)
    }

    @Test
    fun blockedBackendLeavesEdtFreeAndShutdownDrainsQueuedTransitions() {
        val started = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val manager = DesktopWakeInhibitionManager {
            object : DesktopWakeInhibitor {
                override fun start(): Boolean {
                    events += "start"
                    started.countDown()
                    unblock.await()
                    return true
                }
                override fun stop() { events += "stop" }
                override fun close() { events += "close" }
            }
        }
        val handle = JvmScreenWakeLock(manager)
        try {
            EventQueue.invokeLater { handle.acquire() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            EventQueue.invokeLater {
                handle.release()
                handle.acquire()
                returned.countDown()
            }
            assertTrue(returned.await(5, TimeUnit.SECONDS), "The EDT waited for the wake backend")
            assertEquals(listOf("start"), events.toList())
            val shuttingDown = CountDownLatch(1)
            val drained = CountDownLatch(1)
            thread(isDaemon = true) {
                shuttingDown.countDown()
                manager.shutdown()
                drained.countDown()
            }
            assertTrue(shuttingDown.await(5, TimeUnit.SECONDS))
            assertFalse(drained.await(100, TimeUnit.MILLISECONDS), "Shutdown skipped blocked and queued work")
            unblock.countDown()
            assertTrue(drained.await(5, TimeUnit.SECONDS))
        } finally {
            unblock.countDown()
            manager.shutdown()
        }
        assertEquals(listOf("start", "stop", "start", "close"), events.toList())
    }

    @Test
    fun shutdownClearsBackendWhenCloseThrows() {
        var closeCalls = 0
        val backend = object : DesktopWakeInhibitor {
            override fun start(): Boolean = true
            override fun stop() = Unit
            override fun close() {
                closeCalls++
                error("Backend close failed")
            }
        }
        val manager = DesktopWakeInhibitionManager { backend }

        manager.acquire()
        manager.shutdown()
        manager.shutdown()

        assertEquals(1, closeCalls)
        // Check the retained reference without exposing the worker's private state in production.
        val backendField = DesktopWakeInhibitionManager::class.java.getDeclaredField("backend")
        backendField.isAccessible = true
        assertNull(backendField.get(manager))
    }

    @Test
    fun commandInhibitorStopsOnlyTheProcessItStarted() {
        val owned = RecordingOwnedProcess(isAlive = true)
        val unrelated = RecordingOwnedProcess(isAlive = true)
        val commands = mutableListOf<List<String>>()
        val inhibitor = CommandWakeInhibitor(
            command = listOf("inhibitor", "--reason", "slideshow"),
            processStarter = OwnedProcessStarter { command ->
                commands += command
                owned
            },
        )

        assertTrue(inhibitor.start())
        assertTrue(inhibitor.start())
        assertEquals(1, commands.size)
        inhibitor.stop()
        inhibitor.stop()

        assertEquals(1, owned.stopCalls)
        assertEquals(0, unrelated.stopCalls)
    }

    @Test
    fun missingCommandIsASafeUnsupportedFallback() {
        val inhibitor = CommandWakeInhibitor(
            command = listOf("missing-inhibitor"),
            processStarter = OwnedProcessStarter { null },
        )

        assertFalse(inhibitor.start())
        inhibitor.stop()
        inhibitor.close()
    }

    @Test
    fun windowsAcquireResetAndShutdownUseOneDedicatedOwnerThread() {
        val flags = Collections.synchronizedList(mutableListOf<Int>())
        val threads = Collections.synchronizedList(mutableListOf<Thread>())
        val inhibitor = WindowsWakeInhibitor(
            executionStateApi = WindowsExecutionStateApi { state ->
                flags += state
                threads += Thread.currentThread()
                true
            },
        )

        val manager = DesktopWakeInhibitionManager { inhibitor }
        val handle = JvmScreenWakeLock(manager)
        handle.acquire()
        handle.acquire()
        handle.release()
        handle.release()
        handle.acquire()
        manager.shutdown()

        assertEquals(
            listOf(
                WINDOWS_ACTIVE_EXECUTION_STATE,
                WINDOWS_RESET_EXECUTION_STATE,
                WINDOWS_ACTIVE_EXECUTION_STATE,
                WINDOWS_RESET_EXECUTION_STATE,
            ),
            flags,
        )
        val worker = threads.distinct().single()
        assertTrue(worker.isDaemon)
        assertEquals("ImmichGallery-WakeInhibition", worker.name)
    }

    @Test
    fun shutdownHookRegistersOnceAndReleasesTheOwnedBackendOnce() {
        val hooks = mutableListOf<() -> Unit>()
        val backend = RecordingWakeInhibitor()
        val manager = DesktopWakeInhibitionManager { backend }
        val installer = JvmWakeInhibitionShutdownHookInstaller(
            registrar = JvmShutdownHookRegistrar { action -> hooks += action },
            shutdown = manager::shutdown,
        )

        assertTrue(installer.install())
        assertFalse(installer.install())
        assertEquals(1, hooks.size)

        manager.acquire()
        hooks.single().invoke()
        hooks.single().invoke()
        manager.acquire()

        assertEquals(1, backend.starts)
        assertEquals(1, backend.closes)
    }
}

private class RecordingWakeInhibitor : DesktopWakeInhibitor {
    var starts = 0
    var stops = 0
    var closes = 0

    override fun start(): Boolean {
        starts += 1
        return true
    }

    override fun stop() {
        stops += 1
    }

    override fun close() {
        closes += 1
    }
}

private class RecordingOwnedProcess(
    override var isAlive: Boolean,
) : OwnedProcess {
    var stopCalls = 0

    override fun stopOwnedTree() {
        stopCalls += 1
        isAlive = false
    }
}
