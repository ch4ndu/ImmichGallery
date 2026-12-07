package com.udnahc.immichgallery.ui.component

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.HttpUtil
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.ServerSessionConfiguration
import com.udnahc.immichgallery.di.matchesServerOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal val androidVideoHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build()

private val videoBodyReader = Dispatchers.IO.asExecutor()

@OptIn(UnstableApi::class)
private class VideoConnection(private val call: Call, val spec: DataSpec) : Callback {
    private val headers = CompletableFuture<Response>()
    private var pendingFill: CompletableFuture<Boolean>? = null
    private var closed = false
    @Volatile var response: Response? = null
    var remaining = 0L

    fun awaitHeaders(): Response {
        call.enqueue(this)
        return awaitIo(headers)
    }

    fun readBody(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = response?.body?.source() ?: throw InterruptedIOException("Video connection closed")
        while (true) {
            val fill = synchronized(this) {
                if (closed || Thread.currentThread().isInterrupted) throw InterruptedIOException("Video read interrupted")
                if (source.buffer.size > 0L) return source.buffer.read(buffer, offset, length)
                // Only the worker touches the socket. Only the loader writes to Media3's buffer.
                CompletableFuture.supplyAsync({ source.request(1L) }, videoBodyReader).also { pendingFill = it }
            }
            if (!awaitIo(fill)) return C.RESULT_END_OF_INPUT
        }
    }

    private fun <T> awaitIo(future: CompletableFuture<T>): T {
        try {
            val value = future.get()
            if (Thread.interrupted()) throw InterruptedException()
            return value
        } catch (interrupted: InterruptedException) {
            try {
                close()
            } finally {
                Thread.currentThread().interrupt()
            }
            throw InterruptedIOException("Video load interrupted").apply { initCause(interrupted) }
        } catch (failed: ExecutionException) {
            throw (failed.cause ?: IOException(failed))
        }
    }

    override fun onResponse(call: Call, response: Response) {
        if (!headers.complete(response)) response.close()
    }

    override fun onFailure(call: Call, e: IOException) {
        headers.completeExceptionally(e)
    }

    fun close(cancelCall: Boolean = true) {
        val fill = synchronized(this) {
            if (closed) return
            closed = true
            pendingFill
        }
        try {
            if (cancelCall) call.cancel()
        } finally {
            if (headers.isDone || !headers.completeExceptionally(InterruptedIOException("Video connection closed"))) {
                headers.thenAccept { opened ->
                    // An active fill owns Okio's buffer until the cancelled socket read exits.
                    if (fill == null || fill.isDone) {
                        opened.close()
                    } else {
                        fill.whenComplete { _: Boolean?, _: Throwable? -> opened.close() }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal class AndroidAuthenticatedVideoDataSource private constructor(
    private val session: ServerSessionConfiguration?,
    private val client: Call.Factory
) : BaseDataSource(true), Closeable {
    class Factory(
        configuration: ServerConfigRepository,
        apiKey: String,
        private val client: Call.Factory = androidVideoHttpClient
    ) : DataSource.Factory {
        // Every range request for this player uses the session captured when it was created.
        private val session = configuration.currentSession().takeIf { it.apiKey == apiKey }
        override fun createDataSource() = AndroidAuthenticatedVideoDataSource(session, client)
    }

    @Volatile private var active: VideoConnection? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val target = dataSpec.uri.toString().toHttpUrlOrNull() ?: throw HttpDataSourceException.createForIOException(
            IOException("Invalid video URL"), dataSpec, HttpDataSourceException.TYPE_OPEN
        )
        val request = Request.Builder().url(target).header("Accept-Encoding", "identity")
        if (session != null && session.apiKey.isNotBlank() && target.matchesServerOrigin(session.serverUrl)) {
            request.header(API_KEY_HEADER, session.apiKey)
        }
        val position = dataSpec.position
        val length = dataSpec.length
        HttpUtil.buildRangeRequestHeader(position, length)?.let { request.header("Range", it) }
        val connection = VideoConnection(client.newCall(request.build()), dataSpec)
        synchronized(this) {
            check(active == null) { "Video data source is already open" }
            active = connection
        }
        try {
            val opened = connection.awaitHeaders()
            if (!opened.isSuccessful) {
                val cause = if (opened.code == 416) {
                    if (opened.isAtDocumentEnd(position)) {
                        startTransfer(connection, opened)
                        connection.close(cancelCall = false)
                        return if (length != C.LENGTH_UNSET.toLong()) length else 0L
                    }
                    DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                } else null
                throw InvalidResponseCodeException(
                    opened.code, opened.message, cause, opened.headers.toMultimap(), dataSpec, Util.EMPTY_BYTE_ARRAY
                )
            }
            val body = opened.body ?: throw IOException("Missing video response body")
            val skip = if (opened.code == 200) position else 0L
            val contentLength = body.contentLength()
            connection.remaining = when {
                length != C.LENGTH_UNSET.toLong() -> length
                contentLength != C.LENGTH_UNSET.toLong() -> (contentLength - skip).coerceAtLeast(0L)
                else -> C.LENGTH_UNSET.toLong()
            }
            startTransfer(connection, opened)
            if (skip > 0) {
                val scratch = ByteArray(DEFAULT_BUFFER_SIZE)
                var left = skip
                while (left > 0) {
                    val count = connection.readBody(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                    if (count == -1) throw positionOutOfRange(dataSpec)
                    reportBytes(connection, count)
                    left -= count
                }
            }
            return connection.remaining
        } catch (failure: Throwable) {
            closeAfterFailure(connection, failure, HttpDataSourceException.TYPE_OPEN)
        }
    }

    private fun Response.isAtDocumentEnd(position: Long): Boolean {
        val range = header("Content-Range") ?: return false
        val size = try {
            HttpUtil.getDocumentSize(range)
        } catch (_: NumberFormatException) {
            return false
        }
        return size != C.LENGTH_UNSET.toLong() && position == size
    }

    @Synchronized
    private fun startTransfer(connection: VideoConnection, opened: Response) {
        if (active !== connection) throw InterruptedIOException("Video connection closed")
        connection.response = opened
        transferStarted(connection.spec)
    }

    @Synchronized
    private fun reportBytes(connection: VideoConnection, count: Int) {
        if (active !== connection) throw InterruptedIOException("Video connection closed")
        bytesTransferred(count)
    }

    private fun positionOutOfRange(spec: DataSpec) =
        HttpDataSourceException(
            spec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSourceException.TYPE_OPEN
        )

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val connection = active ?: return C.RESULT_END_OF_INPUT
        val remaining = connection.remaining
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val limit = if (remaining < 0) length else minOf(remaining, length.toLong()).toInt()
        try {
            val count = connection.readBody(buffer, offset, limit)
            if (count > 0) {
                if (remaining > 0) connection.remaining -= count
                reportBytes(connection, count)
            }
            return count
        } catch (failure: Throwable) {
            closeAfterFailure(connection, failure, HttpDataSourceException.TYPE_READ)
        }
    }

    private fun closeAfterFailure(
        connection: VideoConnection, failure: Throwable, type: @HttpDataSourceException.Type Int
    ): Nothing {
        closeConnection(connection)
        throw when {
            failure is HttpDataSourceException -> failure
            failure is InterruptedIOException && failure !is SocketTimeoutException -> failure
            failure is IOException -> HttpDataSourceException.createForIOException(failure, connection.spec, type)
            else -> failure
        }
    }

    override fun getUri(): Uri? = active?.takeIf { it.response != null }?.spec?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.response?.headers?.toMultimap().orEmpty()

    override fun close() {
        active?.let(::closeConnection)
    }

    @Synchronized
    private fun closeConnection(connection: VideoConnection) {
        if (active !== connection) return
        active = null
        try {
            connection.close()
        } finally {
            if (connection.response != null) {
                connection.response = null
                transferEnded()
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal class OpeningFastRetryPolicy : DefaultLoadErrorHandlingPolicy(), Player.Listener {
    @Volatile private var openingPhase = true

    override fun onTracksChanged(tracks: Tracks) {
        if (!tracks.isEmpty) openingPhase = false
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (openingPhase) 1 else super.getMinimumLoadableRetryCount(dataType)

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        retryDelay(super.getRetryDelayMsFor(loadErrorInfo))

    internal fun retryDelay(delayMs: Long): Long =
        if (openingPhase && delayMs != C.TIME_UNSET) 0L else delayMs
}
