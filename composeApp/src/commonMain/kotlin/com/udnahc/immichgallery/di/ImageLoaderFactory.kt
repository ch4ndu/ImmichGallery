package com.udnahc.immichgallery.di

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.http.Url
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import okio.use
import kotlin.random.Random

class ManagedImageLoader internal constructor(
    val imageLoader: ImageLoader,
    private val stopImageLoader: () -> Unit = imageLoader::shutdown,
    private val closeDiskCache: () -> Unit = {
        imageLoader.diskCache?.shutdown()
    },
    private val closeOwnedResources: () -> Unit = {}
) {
    fun shutdown() {
        stopImageLoader()
        closeDiskCache()
        closeOwnedResources()
    }
}

expect fun createImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    serverConfigRepository: ServerConfigRepository,
    deferDiskCacheDirectoryCreation: Boolean = false
): ManagedImageLoader

internal fun imageDiskCacheInitializer(
    fileSystem: FileSystem,
    deferDiskCacheDirectoryCreation: Boolean,
    directory: () -> Path
): () -> DiskCache {
    val cacheDirectory = lazy {
        directory().also { path ->
            fileSystem.createDirectories(path)
            if (!fileSystem.metadata(fileSystem.canonicalize(path)).isDirectory) {
                throw IOException("Invalid image cache directory")
            }
        }
    }
    if (!deferDiskCacheDirectoryCreation) {
        val probe = cacheDirectory.value / ".write-probe-${Random.nextBytes(16).toHexString()}"
        val sink = fileSystem.sink(probe, mustCreate = true)
        try {
            sink.buffer().use { it.writeByte(0) }
        } finally {
            fileSystem.delete(probe, mustExist = true)
        }
    }
    return {
        DiskCache.Builder().directory(cacheDirectory.value).maxSizePercent(0.20).build()
    }
}

internal expect fun stableImageLoaderContext(context: PlatformContext): PlatformContext

internal fun createAuthenticatedImageHttpClient(
    baseClient: HttpClient,
    serverConfigRepository: ServerConfigRepository
): HttpClient {
    val exactOriginAuth = createClientPlugin("ExactOriginImageAuth") {
        onRequest { request, _ ->
            val session = serverConfigRepository.currentSession()
            if (session.apiKey.isNotBlank() && isExactConfiguredOrigin(
                    requestUrl = request.url.build(),
                    configuredServerUrl = session.serverUrl
                )
            ) {
                request.header("x-api-key", session.apiKey)
            }
        }
    }
    return baseClient.config {
        followRedirects = false
        install(exactOriginAuth)
    }
}

internal fun isExactConfiguredOrigin(
    requestUrl: Url,
    configuredServerUrl: String
): Boolean {
    if (configuredServerUrl.isBlank() ||
        !(configuredServerUrl.startsWith("http://", ignoreCase = true) ||
            configuredServerUrl.startsWith("https://", ignoreCase = true))
    ) return false

    // Ktor supplies a default host when the configured authority has none.
    val authority = configuredServerUrl.substringAfter("://").takeWhile { it !in "/?#" }
    if (authority.substringAfterLast('@').substringBefore(':').isBlank()) return false

    val configured = try {
        Url(configuredServerUrl)
    } catch (_: Throwable) {
        return false
    }
    return configured.host.isNotBlank() &&
            requestUrl.protocol == configured.protocol &&
            requestUrl.host.equals(configured.host, ignoreCase = true) &&
            requestUrl.port == configured.port
}
