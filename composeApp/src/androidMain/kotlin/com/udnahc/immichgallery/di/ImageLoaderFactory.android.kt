package com.udnahc.immichgallery.di

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit

private const val DECODE_PARALLELISM = 4

internal actual fun stableImageLoaderContext(context: PlatformContext): PlatformContext =
    context.applicationContext

@OptIn(ExperimentalCoroutinesApi::class)
actual fun createImageLoader(
    context: PlatformContext,
    httpClient: HttpClient,
    serverConfigRepository: ServerConfigRepository,
    deferDiskCacheDirectoryCreation: Boolean
): ManagedImageLoader {
    val diskCache = imageDiskCacheInitializer(FileSystem.SYSTEM, deferDiskCacheDirectoryCreation) {
        context.cacheDir.toOkioPath() / "immichgallery_images"
    }
    val imageClient = buildAndroidImageClient(serverConfigRepository)
    val imageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(imageClient))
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
        closeOwnedResources = {
            imageClient.dispatcher.cancelAll()
            imageClient.connectionPool.evictAll()
            imageClient.dispatcher.executorService.shutdown()
        }
    )
}

internal fun buildAndroidImageClient(
    serverConfigRepository: ServerConfigRepository
): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val session = serverConfigRepository.currentSession()
            val request = if (session.apiKey.isBlank() || !chain.request().url.matchesServerOrigin(session.serverUrl)) {
                chain.request()
            } else {
                chain.request()
                    .newBuilder()
                    .header("x-api-key", session.apiKey)
                    .build()
            }
            chain.proceed(request)
        }
        .build()

internal fun HttpUrl.matchesServerOrigin(serverUrl: String): Boolean {
    val origin = serverUrl.toHttpUrlOrNull() ?: return false
    // OkHttp canonicalizes host names and supplies the effective port for both URLs.
    return scheme == origin.scheme && host == origin.host && port == origin.port
}
