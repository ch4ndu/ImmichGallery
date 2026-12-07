package com.udnahc.immichgallery.di

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File

private const val DECODE_PARALLELISM = 4

internal actual fun stableImageLoaderContext(context: PlatformContext): PlatformContext = context

actual fun createImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    serverConfigRepository: ServerConfigRepository,
    deferDiskCacheDirectoryCreation: Boolean
): ManagedImageLoader = createJvmImageLoader(
    context, httpClient, serverConfigRepository, deferDiskCacheDirectoryCreation,
    File(System.getProperty("user.home"), ".immichgallery/cache/images").toOkioPath()
)

@OptIn(ExperimentalCoilApi::class, ExperimentalCoroutinesApi::class)
internal fun createJvmImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    serverConfigRepository: ServerConfigRepository,
    deferDiskCacheDirectoryCreation: Boolean,
    cacheDirectory: Path
): ManagedImageLoader {
    val diskCache = imageDiskCacheInitializer(FileSystem.SYSTEM, deferDiskCacheDirectoryCreation) { cacheDirectory }
    val imageClient = createAuthenticatedImageHttpClient(httpClient, serverConfigRepository)
    val imageLoader = ImageLoader.Builder(context)
        .components {
            add(KtorNetworkFetcherFactory(httpClient = imageClient))
        }
        .decoderCoroutineContext(Dispatchers.Default.limitedParallelism(DECODE_PARALLELISM))
        .memoryCachePolicy(CachePolicy.ENABLED)
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(context, percent = 0.25)
                .build()
        }
        .diskCachePolicy(CachePolicy.ENABLED)
        .diskCache(diskCache)
        .build()
    return ManagedImageLoader(
        imageLoader = imageLoader,
        closeOwnedResources = imageClient::close
    )
}
