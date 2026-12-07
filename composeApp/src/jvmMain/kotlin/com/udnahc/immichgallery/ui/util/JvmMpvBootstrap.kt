package com.udnahc.immichgallery.ui.util

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import java.time.Instant
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.coroutines.EmptyCoroutineContext
import org.openani.mediamp.mpv.MpvMediampPlayer

/**
 * Fail-closed availability boundary for the packaged host mpv runtime. The runtime jar's loader
 * extracts and validates its declared natives; there is no installed or system fallback.
 */
internal object JvmMpvBootstrap {
    private val preparation = JvmMpvPreparation { retrying ->
        if (!retrying) {
            if (JvmDesktopTarget.detect()?.operatingSystem == JvmDesktopOperatingSystem.Windows) {
                pruneStaleMpvRetryDirectories(Path.of(System.getProperty("java.io.tmpdir")))
            }
            MpvMediampPlayer.prepareLibraries()
        } else {
            // MediaMP skips extraction when its wrapper file already exists. A failed copy
            // may have left that wrapper behind, so retry only in a new owned directory.
            val directory = Files.createTempDirectory("immichgallery-mpv-retry-${ProcessHandle.current().pid()}-").toFile()
            try {
                MpvMediampPlayer.prepareLibraries(directory.absolutePath)
            } catch (failure: IOException) {
                // IOException occurs before native load; these partial files are safe to remove.
                runCatching { directory.deleteRecursively() }
                throw failure
            } finally {
                // Successful (or partially native-loaded) files stay in place until process exit.
                // Register parents first because deleteOnExit removes entries in reverse order.
                directory.walkTopDown().forEach { it.deleteOnExit() }
            }
        }
    }

    /** Successful preparation is once-only; only an explicit Retry may repeat failed extraction. */
    fun initialize(retryPreparation: Boolean = false): JvmMpvAvailability =
        preparation.initialize(retryPreparation)

    /** Null when the runtime is unavailable or native construction fails. Call on the UI thread. */
    fun createPlayer(): MpvMediampPlayer? =
        if (initialize() == JvmMpvAvailability.Ready) {
            nativeBoundary { MpvMediampPlayer(Unit, EmptyCoroutineContext) }
        } else null

    // Extraction, validation and native construction are synchronous, so no cancellation is masked.
    private inline fun <T : Any> nativeBoundary(block: () -> T): T? =
        try {
            block()
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
}

private val retryDirectoryName = Regex("""immichgallery-mpv-retry(?:-(\d+)-)?\d+""")
private val legacyRetryInactivity = Duration.ofDays(1)

@OptIn(ExperimentalPathApi::class)
internal fun pruneStaleMpvRetryDirectories(root: Path, now: Instant = Instant.now()) {
    try {
        Files.newDirectoryStream(root, "immichgallery-mpv-retry*").use { directories ->
            for (directory in directories) {
                val match = retryDirectoryName.matchEntire(directory.fileName.toString()) ?: continue
                try {
                    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue
                    val owner = match.groups[1]?.value?.toLong()
                    if (owner == null) {
                        if (!isUnusedLegacyRetryDirectory(directory, now.minus(legacyRetryInactivity))) continue
                    } else if (ProcessHandle.of(owner).map { it.isAlive }.orElse(false)) continue
                    directory.deleteRecursively()
                } catch (_: Exception) {
                    // A locked or inaccessible sibling must not prevent cleanup of the others.
                }
            }
        }
    } catch (_: Exception) {
        // Temp-directory enumeration is best effort; allow native preparation to proceed.
    }
}

private fun isUnusedLegacyRetryDirectory(directory: Path, cutoff: Instant): Boolean =
    Files.walk(directory).use { entries ->
        entries.allMatch { path ->
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (attributes.lastModifiedTime().toInstant().isAfter(cutoff)) return@allMatch false
            if (attributes.isDirectory) return@allMatch true
            if (!attributes.isRegularFile) return@allMatch false
            // Check the whole tree before deleting even an unlocked sibling of a loaded DLL.
            FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                channel.tryLock()?.use { true } == true
            }
        }
    }

internal enum class JvmMpvAvailability { Ready, RetryableFailure, Unavailable }

/** Injected preparation boundary keeps retry policy testable without loading native libraries. */
internal class JvmMpvPreparation(private val prepareLibraries: (retrying: Boolean) -> Unit) {
    private var availability: JvmMpvAvailability? = null

    @Synchronized
    fun initialize(retryPreparation: Boolean = false): JvmMpvAvailability {
        val previous = availability
        if (previous != null && !(retryPreparation && previous == JvmMpvAvailability.RetryableFailure)) {
            return previous
        }
        // In MediaMP 0.5.1, IO failures precede System.load. Missing/invalid classpath
        // content, security failures and linkage errors must never reconfigure a native runtime.
        return try {
            prepareLibraries(previous == JvmMpvAvailability.RetryableFailure)
            JvmMpvAvailability.Ready
        } catch (_: IOException) {
            JvmMpvAvailability.RetryableFailure
        } catch (_: Exception) {
            JvmMpvAvailability.Unavailable
        } catch (_: LinkageError) {
            JvmMpvAvailability.Unavailable
        }.also { availability = it }
    }
}
