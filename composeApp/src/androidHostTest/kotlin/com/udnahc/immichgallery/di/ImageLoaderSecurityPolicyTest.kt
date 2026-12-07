package android.net

import android.os.Parcel
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.di.buildAndroidImageClient
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.component.AndroidAuthenticatedVideoDataSource
import com.udnahc.immichgallery.ui.component.OpeningFastRetryPolicy
import com.udnahc.immichgallery.ui.component.androidVideoHttpClient
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@androidx.annotation.OptIn(UnstableApi::class)
class ImageLoaderSecurityPolicyTest {
    @Test
    fun imageClientDisablesRedirectsAndAuthenticatesOnlyExactOrigin() {
        val configuration = ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example:443/base", "image-key")
        }
        val headers = mutableMapOf<String, String?>()
        val base = buildAndroidImageClient(configuration)
        val client = base.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                headers[request.url.host] = request.header("x-api-key")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("image".toResponseBody())
                    .build()
            }
            .build()

        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(60_000, client.readTimeoutMillis)
        client.newCall(Request.Builder().url("https://immich.example/image").build()).execute().close()
        client.newCall(Request.Builder().url("https://cdn.example/image").build()).execute().close()

        assertEquals("image-key", headers["immich.example"])
        assertNull(headers["cdn.example"])
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun directLocalHttpWorksAndARedirectNeverReachesItsDestination() {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        val received = CopyOnWriteArrayList<Pair<String, String?>>()
        val serving = FutureTask {
            while (!server.isClosed) {
                val peer = try { server.accept() } catch (error: SocketException) {
                    if (server.isClosed) break else throw error
                }
                peer.use { socket ->
                    socket.soTimeout = 5_000
                    val lines = socket.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
                    val path = lines.first().split(' ')[1]
                    received += path to lines.firstOrNull { it.startsWith("x-api-key:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                    val reply = if (path == "/redirect") {
                        "302 Found\r\nLocation: http://localhost:${server.localPort}/target\r\nContent-Length: 0\r\n\r\n"
                    } else {
                        "200 OK\r\nContent-Length: 3\r\n\r\nLAN"
                    }
                    socket.getOutputStream().write("HTTP/1.1 $reply".encodeToByteArray())
                }
            }
        }
        thread(isDaemon = true) { serving.run() }
        try {
            val config = ServerConfigRepository(TestSettings()).apply { replaceSession(origin, "lan-key") }
            val loopbackClient = androidVideoHttpClient.newBuilder()
                .proxy(Proxy.NO_PROXY).callTimeout(5, TimeUnit.SECONDS).build()
            val factory = AndroidAuthenticatedVideoDataSource.Factory(config, "lan-key", loopbackClient)
            assertFalse(androidVideoHttpClient.followRedirects)
            assertFalse(androidVideoHttpClient.followSslRedirects)
            assertEquals(15_000, androidVideoHttpClient.connectTimeoutMillis)
            assertEquals(60_000, androidVideoHttpClient.readTimeoutMillis)
            factory.createDataSource().use { stream ->
                assertEquals(3L, stream.open("$origin/video", 0, -1))
                val bytes = ByteArray(3)
                var offset = 0
                while (offset < bytes.size) {
                    val count = stream.read(bytes, offset, bytes.size - offset)
                    check(count > 0)
                    offset += count
                }
                assertEquals("LAN", bytes.decodeToString())
            }
            factory.createDataSource().use { stream ->
                assertFailsWith<InvalidResponseCodeException> { stream.open("$origin/redirect", 0, -1) }
            }
            assertEquals(listOf("/video" to "lan-key", "/redirect" to "lan-key"), received.toList())
        } finally {
            server.close()
            serving.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun credentialsArePinnedAcrossSeeksAndSentOnlyToTheExactOrigin() {
        val config = ServerConfigRepository(TestSettings()).apply {
            replaceSession("http://immich.lan:80/base", "first")
        }
        val requests = mutableListOf<Pair<String?, String?>>()
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.header("x-api-key") to request.header("Range")
            videoResponse(request, 200, "abcdef")
        }.build()
        val factory = AndroidAuthenticatedVideoDataSource.Factory(config, "first", client)
        val url = "http://immich.lan/video"
        factory.createDataSource().use { it.open(url, 0, -1) }
        config.replaceSession("http://immich.lan/base", "replacement")
        factory.createDataSource().use { it.open(url, 2, 2) }
        for (other in listOf("http://other.lan/video", "http://immich.lan:81/video", "https://immich.lan/video")) {
            factory.createDataSource().use { it.open(other, 0, -1) }
        }
        AndroidAuthenticatedVideoDataSource.Factory(config, "replacement", client)
            .createDataSource().use { it.open(url, 0, -1) }
        assertEquals(listOf("first", "first", null, null, null, "replacement"), requests.map { it.first })
        assertEquals("bytes=2-3", requests[1].second)
    }

    @Test
    fun partialAndIgnoredRangesRespectByteLimitsAndCloseEveryBody() {
        val origin = "http://immich.lan"
        val config = ServerConfigRepository(TestSettings()).apply { replaceSession(origin, "key") }
        var closes = 0
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            when (request.url.encodedPath) {
                "/partial" -> videoResponse(request, 206, "cdef") { closes++ }
                "/redirect" -> videoResponse(request, 302, "") { closes++ }
                else -> videoResponse(request, 200, "abcdef") { closes++ }
            }
        }.build()
        val factory = AndroidAuthenticatedVideoDataSource.Factory(config, "key", client)
        for (path in listOf("partial", "full")) {
            var transferred = 0
            factory.createDataSource().use { stream ->
                stream.addTransferListener(byteListener { transferred += it })
                assertEquals(2L, stream.open("$origin/$path", 2, 2))
                val bytes = ByteArray(5)
                assertEquals(2, stream.read(bytes, 1, 4))
                assertEquals("cd", bytes.decodeToString(1, 3))
                assertEquals(C.RESULT_END_OF_INPUT, stream.read(bytes, 0, bytes.size))
            }
            assertEquals(if (path == "partial") 2 else 4, transferred)
        }
        assertEquals(2, closes)
        val failed = factory.createDataSource()
        assertFailsWith<IOException> { failed.open("$origin/full", 20, -1) }
        assertEquals(3, closes) // The failed open itself closed the body.
        failed.close()
        assertEquals(3, closes)
        assertFailsWith<InvalidResponseCodeException> { failed.open("$origin/redirect", 0, -1) }
        assertEquals(4, closes)
    }

    @Test
    fun interruptingTheLoaderCancelsTheCallBeforeDelayedHeadersAndClosesTheLateResponse() {
        verifyCancellationBeforeHeaders(interruptLoader = true)
    }

    @Test
    fun closingTheDataSourceCancelsTheCallAndWakesTheLoaderBeforeDelayedHeaders() {
        verifyCancellationBeforeHeaders(interruptLoader = false)
    }

    private fun verifyCancellationBeforeHeaders(interruptLoader: Boolean) {
        val ready = CountDownLatch(1)
        val deliver = CountDownLatch(1)
        val bodyClosed = CountDownLatch(1)
        val activeCall = AtomicReference<Call>()
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            videoResponse(chain.request(), 200, "late") { bodyClosed.countDown() }
        }.build()
        val delayedCallbacks = Call.Factory { request ->
            val realCall = client.newCall(request)
            activeCall.set(realCall)
            object : Call by realCall {
                override fun enqueue(responseCallback: Callback) {
                    realCall.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) = responseCallback.onFailure(call, e)
                        override fun onResponse(call: Call, response: Response) {
                            ready.countDown()
                            if (deliver.await(10, TimeUnit.SECONDS)) {
                                responseCallback.onResponse(call, response)
                            } else {
                                response.close()
                                responseCallback.onFailure(call, IOException("Test delivery timed out"))
                            }
                        }
                    })
                }
            }
        }
        val source = AndroidAuthenticatedVideoDataSource.Factory(ServerConfigRepository(TestSettings()), "", delayedCallbacks)
            .createDataSource()
        val loader = FutureTask {
            assertFailsWith<InterruptedIOException> { source.open("http://immich.lan/video", 0, -1) }
            Thread.currentThread().isInterrupted
        }
        val thread = thread(isDaemon = true) { loader.run() }
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            if (interruptLoader) thread.interrupt() else source.close()
            assertEquals(interruptLoader, loader.get(2, TimeUnit.SECONDS))
            assertTrue(activeCall.get().isCanceled())
            assertEquals(1L, bodyClosed.count)
            deliver.countDown()
            assertTrue(bodyClosed.await(2, TimeUnit.SECONDS))
        } finally {
            deliver.countDown()
            source.close()
        }
    }

    @Test
    fun ignoredRangeSkipStopsAtTheFirstInterruptedChunkAndClosesTheBody() {
        val chunk = DEFAULT_BUFFER_SIZE
        val closed = CountDownLatch(1)
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            videoResponse(chain.request(), 200, "x".repeat(chunk * 4)) { closed.countDown() }
        }.build()
        val source = AndroidAuthenticatedVideoDataSource.Factory(ServerConfigRepository(TestSettings()), "", client)
            .createDataSource()
        source.use {
            var skipped = 0
            it.addTransferListener(byteListener { count ->
                skipped += count
                Thread.currentThread().interrupt()
            })
            val loader = FutureTask {
                assertFailsWith<InterruptedIOException> { source.open("http://immich.lan/video", 3L * chunk, -1) }
                Thread.currentThread().isInterrupted
            }
            thread(isDaemon = true) { loader.run() }
            assertTrue(loader.get(2, TimeUnit.SECONDS))
            assertEquals(chunk, skipped)
            assertEquals(0L, closed.count)
        }
    }

    @Test
    fun interruptingOpenCancelsAStalledFirstBodyReadWhenTheServerIgnoresRange() {
        verifyStalledBodyInterruption(position = 5L)
    }

    @Test
    fun interruptingReadCancelsAStalledFirstBodyReadDuringPlayback() {
        verifyStalledBodyInterruption(position = 0L)
    }

    private fun verifyStalledBodyInterruption(position: Long) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val serving = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    val headers = input.lineSequence().takeWhile { it.isNotEmpty() }.toList()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 32\r\n\r\n".encodeToByteArray())
                        flush()
                    }
                    // Withhold the entire body. Only client cancellation can end this exchange.
                    val disconnected = try { input.read() == -1 } catch (_: SocketException) { true }
                    assertTrue(disconnected)
                    headers.firstOrNull { it.startsWith("Range:", ignoreCase = true) }?.substringAfter(':')?.trim()
                }
            }
            thread(isDaemon = true) { serving.run() }
            val bodyReadStarted = CountDownLatch(1)
            val bodyClosed = CountDownLatch(1)
            val activeCall = AtomicReference<Call>()
            val client = androidVideoHttpClient.newBuilder().proxy(Proxy.NO_PROXY).addInterceptor { chain ->
                activeCall.set(chain.call())
                val response = chain.proceed(chain.request())
                val body = checkNotNull(response.body)
                val observed = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        bodyReadStarted.countDown()
                        return super.read(sink, byteCount)
                    }

                    override fun close() {
                        super.close()
                        bodyClosed.countDown()
                    }
                }.buffer()
                response.newBuilder().body(observed.asResponseBody(contentLength = body.contentLength())).build()
            }.build()
            val source = AndroidAuthenticatedVideoDataSource.Factory(ServerConfigRepository(TestSettings()), "", client)
                .createDataSource()
            source.use {
                val loader = FutureTask {
                    assertFailsWith<InterruptedIOException> {
                        val length = source.open("http://127.0.0.1:${server.localPort}/video", position, -1)
                        if (position == 0L) {
                            assertEquals(32L, length)
                            source.read(ByteArray(1), 0, 1)
                        }
                    }
                    Thread.currentThread().isInterrupted
                }
                val loaderThread = thread(isDaemon = true) { loader.run() }
                assertTrue(bodyReadStarted.await(5, TimeUnit.SECONDS))
                assertFalse(loader.isDone)
                val interruptedAt = System.nanoTime()
                loaderThread.interrupt()
                assertTrue(loader.get(1, TimeUnit.SECONDS))
                assertTrue(System.nanoTime() - interruptedAt < TimeUnit.MILLISECONDS.toNanos(1_500))
                assertTrue(activeCall.get().isCanceled())
                assertTrue(bodyClosed.await(1, TimeUnit.SECONDS))
                assertEquals(if (position == 0L) null else "bytes=$position-", serving.get(1, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun media3OpenPreservesHttpStatusAndHeaders() {
        var closed = 0
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val status = request.url.encodedPath.removePrefix("/").toInt()
            videoResponse(request, status, "") { closed++ }.newBuilder()
                .addHeader("X-Video-Test", "first").addHeader("X-Video-Test", "second").build()
        }.build()
        val source: DataSource = AndroidAuthenticatedVideoDataSource.Factory(ServerConfigRepository(TestSettings()), "", client)
            .createDataSource()
        try {
            val statuses = listOf(301, 302, 307, 403, 404, 503)
            for ((index, status) in statuses.withIndex()) {
                val spec = DataSpec(HostVideoUri("http://immich.lan/$status"))
                val failure = assertFailsWith<InvalidResponseCodeException> { source.open(spec) }
                assertEquals(status, failure.responseCode)
                assertEquals("Video", failure.responseMessage)
                assertEquals(listOf("first", "second"), failure.headerFields["X-Video-Test"])
                assertSame(spec, failure.dataSpec)
                assertTrue(failure.responseBody.isEmpty())
                assertEquals(index + 1, closed)
            }
        } finally {
            source.close()
        }
    }

    @Test
    fun http416AtDocumentEndIsEofAndOtherPositionsRetainBothStatusAndRangeCause() {
        var contentRange: String? = null
        var closed = 0
        val client = androidVideoHttpClient.newBuilder().addInterceptor { chain ->
            videoResponse(chain.request(), 416, "") { closed++ }.newBuilder()
                .header("X-Video-Test", "range")
                .apply { contentRange?.let { header("Content-Range", it) } }
                .build()
        }.build()
        val source = AndroidAuthenticatedVideoDataSource.Factory(ServerConfigRepository(TestSettings()), "", client)
            .createDataSource()
        val uri = HostVideoUri("http://immich.lan/video")
        source.use {
            val exactEndCases = listOf(Triple(0L, C.LENGTH_UNSET.toLong(), 0L), Triple(10L, 4L, 4L))
            for ((end, length, expectedOpenLength) in exactEndCases) {
                contentRange = "bytes */$end"
                val before = closed
                assertEquals(expectedOpenLength, source.open(DataSpec(uri, end, length)))
                assertEquals(before + 1, closed)
                assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
                source.close()
                assertEquals(before + 1, closed)
            }

            val rejectedRanges = listOf(
                20L to "bytes */10", 0L to "bytes */10", 0L to null, 0L to "bytes */9223372036854775808"
            )
            for ((position, range) in rejectedRanges) {
                contentRange = range
                val spec = DataSpec(uri, position, C.LENGTH_UNSET.toLong())
                val before = closed
                val error = assertFailsWith<InvalidResponseCodeException> { source.open(spec) }
                assertEquals(416, error.responseCode)
                assertEquals("Video", error.responseMessage)
                assertEquals(listOf("range"), error.headerFields["X-Video-Test"])
                assertEquals(range?.let { listOf(it) }, error.headerFields["Content-Range"])
                assertSame(spec, error.dataSpec)
                assertTrue(DataSourceException.isCausedByPositionOutOfRange(error))
                assertEquals(before + 1, closed)
            }
        }
    }

    @Test
    fun openingRetriesPreserveFatalDelayAndRevertAfterFirstNonemptyTracks() {
        val policy = OpeningFastRetryPolicy()
        val default = DefaultLoadErrorHandlingPolicy()
        policy.onTracksChanged(Tracks.EMPTY)
        assertEquals(1, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        assertEquals(C.TIME_UNSET, policy.retryDelay(C.TIME_UNSET))
        assertEquals(0L, policy.retryDelay(2_000L))

        val group = TrackGroup(Format.Builder().setSampleMimeType("video/mp4").build())
        val tracks = Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        policy.onTracksChanged(Tracks(listOf(tracks)))
        policy.onTracksChanged(Tracks.EMPTY)
        for (type in listOf(C.DATA_TYPE_MEDIA, C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE)) {
            assertEquals(default.getMinimumLoadableRetryCount(type), policy.getMinimumLoadableRetryCount(type))
        }
        assertEquals(C.TIME_UNSET, policy.retryDelay(C.TIME_UNSET))
        assertEquals(2_000L, policy.retryDelay(2_000L))
    }

    private fun AndroidAuthenticatedVideoDataSource.open(url: String, position: Long, length: Long): Long =
        open(DataSpec(HostVideoUri(url), position, length))

    private fun byteListener(onBytes: (Int) -> Unit) = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) =
            onBytes(bytesTransferred)
    }

    private fun videoResponse(request: Request, status: Int, payload: String, closed: () -> Unit = {}): Response {
        val bytes = payload.encodeToByteArray()
        val source = object : ForwardingSource(Buffer().write(bytes)) {
            override fun close() {
                super.close()
                closed()
            }
        }.buffer()
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("Video").body(source.asResponseBody(contentLength = bytes.size.toLong())).build()
    }
}

// The host SDK stubs Uri.parse(). Its package-visible constructor lets the test supply a real
// DataSpec and exercise Media3's DataSource.open() without an emulator or Android runtime.
private class HostVideoUri(value: String) : Uri() {
    private val uri = URI(value)
    override fun toString() = uri.toString()
    override fun isHierarchical() = !uri.isOpaque
    override fun isRelative() = !uri.isAbsolute
    override fun getScheme() = uri.scheme
    override fun getSchemeSpecificPart() = uri.schemeSpecificPart
    override fun getEncodedSchemeSpecificPart() = uri.rawSchemeSpecificPart
    override fun getAuthority() = uri.authority
    override fun getEncodedAuthority() = uri.rawAuthority
    override fun getUserInfo() = uri.userInfo
    override fun getEncodedUserInfo() = uri.rawUserInfo
    override fun getHost() = uri.host
    override fun getPort() = uri.port
    override fun getPath() = uri.path
    override fun getEncodedPath() = uri.rawPath
    override fun getQuery() = uri.query
    override fun getEncodedQuery() = uri.rawQuery
    override fun getFragment() = uri.fragment
    override fun getEncodedFragment() = uri.rawFragment
    override fun getPathSegments() = uri.path.split('/').filter { it.isNotEmpty() }
    override fun getLastPathSegment() = getPathSegments().lastOrNull()
    override fun buildUpon(): Uri.Builder = error("Unused by video transport")
    override fun describeContents() = 0
    override fun writeToParcel(dest: Parcel, flags: Int): Unit = error("Unused by video transport")
}
