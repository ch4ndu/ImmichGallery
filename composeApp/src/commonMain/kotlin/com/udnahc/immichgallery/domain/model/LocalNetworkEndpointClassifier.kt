package com.udnahc.immichgallery.domain.model

import io.ktor.http.Url
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

internal fun interface EndpointHostResolver {
    suspend fun resolve(host: String): List<String>?
}

internal class BoundedEndpointHostResolver(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxConcurrentLookups: Int = DEFAULT_MAX_CONCURRENT_LOOKUPS,
    private val blockingResolve: (String) -> List<String>?
) : EndpointHostResolver {
    private val lookupScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val concurrencyGate = Semaphore(maxConcurrentLookups)

    @OptIn(DelicateCoroutinesApi::class)
    override suspend fun resolve(host: String): List<String>? {
        if (!concurrencyGate.tryAcquire()) return null
        return suspendCancellableCoroutine { continuation ->
            val job = lookupScope.launch(start = CoroutineStart.ATOMIC) {
                val result = try {
                    if (continuation.isActive) {
                        runCatching { blockingResolve(host) }.getOrNull()
                    } else {
                        null
                    }
                } finally {
                    concurrencyGate.release()
                }
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            }
            continuation.invokeOnCancellation {
                job.cancel()
            }
        }
    }

    private companion object {
        const val DEFAULT_MAX_CONCURRENT_LOOKUPS = 4
    }
}

internal enum class EndpointNetworkScope {
    Local,
    Public,
    Unknown
}

internal class LocalNetworkEndpointClassifier(
    private val hostResolver: EndpointHostResolver
) {
    suspend fun classify(serverUrl: String): EndpointNetworkScope {
        val host = normalizedHost(serverUrl) ?: return EndpointNetworkScope.Unknown
        literalScope(host)?.let { return it }
        if (!host.contains('.')) return EndpointNetworkScope.Local
        if (host.endsWith(".local")) return EndpointNetworkScope.Local

        val resolvedAddresses = withTimeoutOrNull(ENDPOINT_RESOLUTION_TIMEOUT_MILLIS) {
            hostResolver.resolve(host)
        } ?: return EndpointNetworkScope.Unknown
        if (resolvedAddresses.isEmpty()) return EndpointNetworkScope.Unknown

        return if (resolvedAddresses.any { literalScope(it) == EndpointNetworkScope.Local }) {
            EndpointNetworkScope.Local
        } else {
            EndpointNetworkScope.Public
        }
    }

    private fun normalizedHost(serverUrl: String): String? = runCatching {
        val url = Url(serverUrl)
        if (url.protocol.name !in HTTP_PROTOCOLS || !serverUrl.contains("://")) return null
        val host = url.host.removePrefix("[").removeSuffix("]").lowercase()
        if (':' in host) host else host.trimEnd('.')
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun literalScope(host: String): EndpointNetworkScope? {
        val ipv4Parts = host.split('.')
        if (ipv4Parts.size == IPV4_PART_COUNT && ipv4Parts.all { it.toIntOrNull() != null }) {
            val octets = ipv4Parts.map { it.toIntOrNull() ?: return EndpointNetworkScope.Unknown }
            if (octets.any { it !in IPV4_OCTET_RANGE }) return EndpointNetworkScope.Unknown
            return if (isLocalIpv4(octets)) EndpointNetworkScope.Local else EndpointNetworkScope.Public
        }

        if (':' !in host) return null
        val bytes = parseIpv6(host) ?: return EndpointNetworkScope.Unknown
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val isLocal = when {
            bytes[15] == 1.toByte() && (0..14).all { bytes[it] == 0.toByte() } -> true
            (first and 0xfe) == 0xfc -> true
            first == 0xfe && (second and 0xc0) == 0x80 -> true
            bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte() &&
                (0..9).all { bytes[it] == 0.toByte() } ->
                isLocalIpv4((12..15).map { bytes[it].toInt() and 0xff })
            else -> false
        }
        return if (isLocal) EndpointNetworkScope.Local else EndpointNetworkScope.Public
    }

    private fun parseIpv6(host: String): ByteArray? {
        val literal = host.substringBefore('%')
        val address = if ('.' in literal) {
            // The dotted suffix occupies the last two 16-bit groups.
            val parts = literal.substringAfterLast(':').split('.')
            if (parts.size != IPV4_PART_COUNT) return null
            val octets = parts.map { part ->
                if (part.length !in 1..3 || part.any { it !in '0'..'9' }) return null
                part.toInt().takeIf { it in IPV4_OCTET_RANGE } ?: return null
            }
            val high = (octets[0] shl 8) or octets[1]
            val low = (octets[2] shl 8) or octets[3]
            "${literal.substringBeforeLast(':')}:${high.toString(16)}:${low.toString(16)}"
        } else {
            literal
        }

        val compression = address.indexOf("::")
        val left = if (compression >= 0) address.substring(0, compression) else address
        val right = if (compression >= 0) address.substring(compression + 2) else ""
        val leftGroups = if (left.isEmpty()) emptyList() else left.split(':')
        val rightGroups = if (right.isEmpty()) emptyList() else right.split(':')
        val omittedGroups = 8 - leftGroups.size - rightGroups.size
        if (compression >= 0 && omittedGroups <= 0) return null
        if (compression < 0 && omittedGroups != 0) return null

        val bytes = ByteArray(16)
        for ((index, group) in (leftGroups + rightGroups).withIndex()) {
            if (group.length !in 1..4 || group.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) {
                return null
            }
            val word = group.toInt(16)
            val offset = 2 * (if (index < leftGroups.size) index else index + omittedGroups)
            bytes[offset] = (word shr 8).toByte()
            bytes[offset + 1] = word.toByte()
        }
        return bytes
    }

    private fun isLocalIpv4(octets: List<Int>): Boolean =
        octets[0] == 10 ||
            octets[0] == 127 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 169 && octets[1] == 254) ||
            (octets[0] == 100 && octets[1] in 64..127)

    private companion object {
        const val ENDPOINT_RESOLUTION_TIMEOUT_MILLIS = 1_500L
        const val IPV4_PART_COUNT = 4
        val IPV4_OCTET_RANGE = 0..255
        val HTTP_PROTOCOLS = setOf("http", "https")
    }
}
