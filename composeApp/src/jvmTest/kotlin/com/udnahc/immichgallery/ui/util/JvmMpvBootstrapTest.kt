package com.udnahc.immichgallery.ui.util

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JvmMpvBootstrapTest {
    @Test
    fun staleRetryDirectoriesArePrunedWhileALiveOwnersLockedRuntimeIsPreserved() {
        val root = Files.createTempDirectory("immichgallery-mpv-test")
        try {
            val stale = Files.createDirectory(root.resolve("immichgallery-mpv-retry-2147483647-1234"))
            val live = Files.createDirectory(root.resolve("immichgallery-mpv-retry-${ProcessHandle.current().pid()}-42"))
            val unrelated = Files.createDirectory(root.resolve("immichgallery-mpv-retry-not-ours"))
            val runtime = live.resolve("running.dll")
            FileChannel.open(runtime, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { file ->
                file.lock().use {
                    pruneStaleMpvRetryDirectories(root)
                    assertTrue(Files.exists(runtime))
                }
            }
            assertFalse(Files.exists(stale))
            assertTrue(Files.exists(unrelated))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyCleanupRequiresAnEntireDayOfInactivityAndUnlockedFilesThroughoutTheTree() {
        val root = Files.createTempDirectory("immichgallery-mpv-legacy")
        val now = Instant.parse("2026-12-07T12:00:00Z")
        val old = FileTime.from(now.minus(24, ChronoUnit.HOURS))
        try {
            val stale = Files.createDirectory(root.resolve("immichgallery-mpv-retry123"))
            val staleFile = Files.createFile(stale.resolve("old.dll"))
            val active = Files.createDirectory(root.resolve("immichgallery-mpv-retry456"))
            val nested = Files.createDirectory(active.resolve("runtime"))
            val recentFile = Files.createFile(nested.resolve("extracting.dll"))
            val locked = Files.createDirectory(root.resolve("immichgallery-mpv-retry789"))
            val sibling = Files.createFile(locked.resolve("unlocked.dll"))
            val inUse = Files.createFile(locked.resolve("in-use.dll"))
            for (path in listOf(staleFile, stale, nested, active, sibling, inUse, locked)) {
                Files.setLastModifiedTime(path, old)
            }
            Files.setLastModifiedTime(recentFile, FileTime.from(now.minus(1, ChronoUnit.MINUTES)))

            FileChannel.open(inUse, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    pruneStaleMpvRetryDirectories(root, now)
                    assertFalse(Files.exists(stale))
                    assertTrue(Files.exists(recentFile))
                    assertTrue(Files.exists(inUse))
                    assertTrue(Files.exists(sibling))
                }
            }
            pruneStaleMpvRetryDirectories(root, now)
            assertFalse(Files.exists(locked))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun transientPreparationFailureWaitsForExplicitRetryAndThenReusesSuccess() {
        val attempts = mutableListOf<Boolean>()
        val preparation = JvmMpvPreparation { retrying ->
            attempts += retrying
            if (attempts.size == 1) throw IOException("interrupted extraction")
        }

        assertEquals(JvmMpvAvailability.RetryableFailure, preparation.initialize())
        repeat(3) { assertEquals(JvmMpvAvailability.RetryableFailure, preparation.initialize()) }
        assertEquals(listOf(false), attempts)

        assertEquals(JvmMpvAvailability.Ready, preparation.initialize(retryPreparation = true))
        repeat(3) {
            assertEquals(JvmMpvAvailability.Ready, preparation.initialize())
            assertEquals(JvmMpvAvailability.Ready, preparation.initialize(retryPreparation = true))
        }
        assertEquals(listOf(false, true), attempts)
    }

    @Test
    fun repeatedTransientFailureRequiresAnotherExplicitRetry() {
        val attempts = mutableListOf<Boolean>()
        val preparation = JvmMpvPreparation { retrying ->
            attempts += retrying
            if (attempts.size <= 2) throw IOException("interrupted extraction")
        }

        assertEquals(JvmMpvAvailability.RetryableFailure, preparation.initialize())
        assertEquals(JvmMpvAvailability.RetryableFailure, preparation.initialize(retryPreparation = true))
        assertEquals(JvmMpvAvailability.RetryableFailure, preparation.initialize())
        assertEquals(listOf(false, true), attempts)
        assertEquals(JvmMpvAvailability.Ready, preparation.initialize(retryPreparation = true))
        assertEquals(listOf(false, true, true), attempts)
    }

    @Test
    fun successfulPreparationIsNeverRepeated() {
        var attempts = 0
        val preparation = JvmMpvPreparation { attempts++ }

        assertEquals(JvmMpvAvailability.Ready, preparation.initialize())
        assertEquals(JvmMpvAvailability.Ready, preparation.initialize())
        assertEquals(JvmMpvAvailability.Ready, preparation.initialize(retryPreparation = true))
        assertEquals(1, attempts)
    }

    @Test
    fun missingInvalidAndIncompatibleRuntimesStayUnavailableAfterExplicitRetry() {
        val failures = listOf(
            IllegalStateException("missing classpath runtime"),
            IllegalArgumentException("missing runtime wrapper"),
            SecurityException("native loading denied"),
            UnsatisfiedLinkError("incompatible native runtime"),
            ExceptionInInitializerError("native loader initialization failed"),
        )
        for (failure in failures) {
            var attempts = 0
            val preparation = JvmMpvPreparation { attempts++; throw failure }
            assertEquals(JvmMpvAvailability.Unavailable, preparation.initialize())
            assertEquals(JvmMpvAvailability.Unavailable, preparation.initialize())
            assertEquals(JvmMpvAvailability.Unavailable, preparation.initialize(retryPreparation = true))
            assertEquals(1, attempts, failure.javaClass.simpleName)
        }
    }
}
