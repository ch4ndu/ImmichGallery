package com.udnahc.immichgallery.data.remote

import com.udnahc.immichgallery.data.model.AlbumDetailResponse
import com.udnahc.immichgallery.data.model.AlbumResponse
import com.udnahc.immichgallery.data.model.ApiKeyPermissionsResponse
import com.udnahc.immichgallery.data.model.AssetEditsRequest
import com.udnahc.immichgallery.data.model.AssetEditsResponse
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.EditableAssetEditsResponse
import com.udnahc.immichgallery.data.model.MemoryResponse
import com.udnahc.immichgallery.data.model.PeopleResponse
import com.udnahc.immichgallery.data.model.SearchResponse
import com.udnahc.immichgallery.data.model.SearchServerFeaturesResponse
import com.udnahc.immichgallery.data.model.SearchTagResponse
import com.udnahc.immichgallery.data.model.SearchUserPreferencesResponse
import com.udnahc.immichgallery.data.model.ServerPingResponse
import com.udnahc.immichgallery.data.model.ServerVersionResponse
import com.udnahc.immichgallery.data.model.StackResponse
import com.udnahc.immichgallery.data.model.TimeBucketResponse
import com.udnahc.immichgallery.data.model.TimelineBucketColumnarResponse
import com.udnahc.immichgallery.data.model.UserResponse
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.domain.model.SearchCriteria
import com.udnahc.immichgallery.domain.model.SearchSuggestionRequest
import com.udnahc.immichgallery.domain.model.SearchSuggestionType
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.JsonConvertException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.parseOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlin.time.Instant

class ImmichApiService(
    private val httpClient: HttpClient,
    private val serverConfigRepository: ServerConfigRepository
) {
    private data class CachedServerVersion(val baseUrl: String, val version: ServerVersionResponse)

    private val versionMutex = Mutex()
    private var cachedVersion: CachedServerVersion? = null

    private fun requestSession(): RequestSession {
        val session = serverConfigRepository.currentSession()
        return RequestSession(
            baseUrl = session.serverUrl.trimEnd('/'),
            apiKey = session.apiKey
        )
    }

    suspend fun ping(): ServerPingResponse {
        return httpClient.get("${requestSession().baseUrl}/api/server/ping").body()
    }

    suspend fun getMyUser(): UserResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/users/me") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun validateConnection(
        serverUrl: String,
        apiKey: String
    ): UserResponse {
        val url = serverUrl.trimEnd('/')
        httpClient.get("$url/api/server/ping").body<ServerPingResponse>()
        httpClient.get("$url/api/albums") {
            header("x-api-key", apiKey)
        }.body<List<AlbumResponse>>()
        return UserResponse()
    }

    suspend fun getTimelineBuckets(): List<TimeBucketResponse> {
        val endpoint = "/api/timeline/buckets"
        val session = requestSession()
        val version = timelineServerVersion(session.baseUrl)
        val response = httpClient.get("${session.baseUrl}$endpoint") {
            header("x-api-key", session.apiKey)
            parameter("withStacked", true)
            parameter("visibility", "timeline")
        }
        val buckets = try {
            response.body<List<TimeBucketResponse>>()
        } catch (_: SerializationException) {
            throw TimelineApiCompatibilityException(
                version.toString(), endpoint, TimelineCompatibilityCategory.DECODING
            )
        } catch (_: JsonConvertException) {
            throw TimelineApiCompatibilityException(
                version.toString(), endpoint, TimelineCompatibilityCategory.DECODING
            )
        }
        val keys = mutableSetOf<String>()
        if (!buckets.all { it.count >= 0 && isTimelineMonthKey(it.timeBucket) && keys.add(it.timeBucket) }) {
            throw TimelineApiCompatibilityException(version.toString(), endpoint, TimelineCompatibilityCategory.SHAPE)
        }
        return buckets
    }

    suspend fun getTimelineBucket(
        timeBucket: String
    ): List<AssetResponse> {
        val endpoint = "/api/timeline/bucket"
        val session = requestSession()
        val version = timelineServerVersion(session.baseUrl)
        val response = httpClient.get("${session.baseUrl}$endpoint") {
            header("x-api-key", session.apiKey)
            parameter("timeBucket", timeBucket)
            parameter("withStacked", true)
            parameter("visibility", "timeline")
        }
        val columnar = try {
            response.body<TimelineBucketColumnarResponse>()
        } catch (_: SerializationException) {
            throw TimelineApiCompatibilityException(
                version.toString(), endpoint, TimelineCompatibilityCategory.DECODING
            )
        } catch (_: JsonConvertException) {
            throw TimelineApiCompatibilityException(
                version.toString(), endpoint, TimelineCompatibilityCategory.DECODING
            )
        }
        val assets = try {
            columnar.toAssetResponses()
        } catch (_: IllegalArgumentException) {
            throw TimelineApiCompatibilityException(version.toString(), endpoint, TimelineCompatibilityCategory.SHAPE)
        }

        val visibilities = setOf("timeline", "archive", "hidden", "locked")
        if (assets.any { it.visibility !in visibilities }) {
            throw TimelineApiCompatibilityException(version.toString(), endpoint, TimelineCompatibilityCategory.SHAPE)
        }
        val members = assets.filter {
            it.visibility == "timeline" && !it.isArchived && (it.type == "IMAGE" || it.type == "VIDEO")
        }
        val ids = mutableSetOf<String>()
        for (member in members) {
            val validDate = member.fileCreatedAt.isEmpty() || Instant.parseOrNull(member.fileCreatedAt) != null
            if (member.id.isBlank() || !validDate || !ids.add(member.id)) {
                throw TimelineApiCompatibilityException(version.toString(), endpoint, TimelineCompatibilityCategory.SHAPE)
            }
        }
        return members
    }

    private suspend fun timelineServerVersion(baseUrl: String): ServerVersionResponse = versionMutex.withLock {
        cachedVersion?.takeIf { it.baseUrl == baseUrl }?.let { return@withLock it.version }
        val version = httpClient.get("$baseUrl/api/server/version").body<ServerVersionResponse>()
        cachedVersion = CachedServerVersion(baseUrl, version)
        version
    }

    suspend fun clearSessionState() = versionMutex.withLock {
        cachedVersion = null
    }

    suspend fun getAlbums(): List<AlbumResponse> {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/albums") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getAlbumDetail(id: String): AlbumDetailResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/albums/$id") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getAlbumAssets(
        id: String,
        page: Int = 1,
        size: Int = 250,
        order: String = "desc"
    ): SearchResponse {
        val session = requestSession()
        return httpClient.post("${session.baseUrl}/api/search/metadata") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(
                AlbumAssetsSearchRequest(
                    albumIds = listOf(id),
                    order = order,
                    page = page,
                    size = size
                )
            )
        }.body()
    }

    suspend fun getPeople(page: Int, size: Int): PeopleResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/people") {
            header("x-api-key", session.apiKey)
            parameter("page", page)
            parameter("size", size)
            parameter("withHidden", true)
        }.body()
    }

    suspend fun getPersonAssets(
        id: String,
        page: Int = 1,
        size: Int = 250
    ): SearchResponse {
        val session = requestSession()
        return httpClient.post("${session.baseUrl}/api/search/metadata") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(PersonAssetsSearchRequest(personIds = listOf(id), page = page, size = size))
        }.body()
    }

    suspend fun searchSmart(
        criteria: SearchCriteria,
        page: Int = 1,
        size: Int = 50
    ): SearchResponse {
        val session = requestSession()
        return httpClient.post("${session.baseUrl}/api/search/smart") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(AdvancedSearchRequestBuilder.buildSmart(criteria, page, size))
        }.body()
    }

    suspend fun searchMetadata(
        criteria: SearchCriteria,
        page: Int = 1,
        size: Int = 50
    ): SearchResponse {
        val session = requestSession()
        return httpClient.post("${session.baseUrl}/api/search/metadata") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(AdvancedSearchRequestBuilder.buildMetadata(criteria, page, size))
        }.body()
    }

    internal suspend fun getThumbnailSizes(): ThumbnailSizes {
        val session = requestSession()
        val config = httpClient.get("${session.baseUrl}/api/config") {
            header("x-api-key", session.apiKey)
        }.body<JsonObject>()
        val image = config["image"] as? JsonObject
        fun reportedSize(rendition: String): Int? {
            val value = (image?.get(rendition) as? JsonObject)?.get("size") as? JsonPrimitive
            return value?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
        }
        return ThumbnailSizes(
            reportedThumbnail = reportedSize("thumbnail"),
            reportedPreview = reportedSize("preview")
        )
    }

    suspend fun getSearchServerFeatures(): SearchServerFeaturesResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/server/features") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getSearchUserPreferences(): SearchUserPreferencesResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/users/me/preferences") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getSearchTags(): List<SearchTagResponse> {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/tags") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getSearchSuggestions(request: SearchSuggestionRequest): List<String?> {
        val normalized = request.normalized()
        val parameters = normalized.toQueryParameters()
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/search/suggestions") {
            header("x-api-key", session.apiKey)
            parameters.forEach { (key, value) -> parameter(key, value) }
        }.body()
    }

    suspend fun searchFavorites(
        page: Int = 1,
        size: Int = 50
    ): SearchResponse {
        val session = requestSession()
        return httpClient.post("${session.baseUrl}/api/search/metadata") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(FavoritesSearchRequest(page = page, size = size))
        }.body()
    }

    suspend fun getAssetInfo(id: String): AssetResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/assets/$id") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getStack(id: String): StackResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/stacks/$id") {
            header("x-api-key", session.apiKey)
        }.body()
    }

    suspend fun getMemories(forDate: LocalDate): List<MemoryResponse> {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/memories") {
            header("x-api-key", session.apiKey)
            parameter("for", memoryDateQuery(forDate))
            parameter("type", "on_this_day")
        }.body()
    }

    internal suspend fun getKeyPermissions(): Set<String> {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/api-keys/me") {
            header("x-api-key", session.apiKey)
        }.body<ApiKeyPermissionsResponse>().permissions.toSet()
    }

    internal suspend fun getCropAssetInfo(id: String): AssetResponse {
        val session = requestSession()
        val response = httpClient.get("${session.baseUrl}/api/assets/$id") {
            header("x-api-key", session.apiKey)
        }.body<JsonObject>()
        // The gallery defaults missing fields to IMAGE and unedited. Neither
        // default is sufficient evidence for replacing the whole edit list.
        require("type" in response && "isEdited" in response)
        return cropSourceJson.decodeFromJsonElement(response)
    }

    internal suspend fun getEditableEdits(id: String): EditableAssetEditsResponse {
        val session = requestSession()
        val response = httpClient.get("${session.baseUrl}/api/assets/$id/edits") {
            header("x-api-key", session.apiKey)
        }
        return Json.decodeFromString(response.bodyAsText())
    }

    internal suspend fun putAssetEdits(id: String, request: AssetEditsRequest): EditableAssetEditsResponse {
        val session = requestSession()
        val response = httpClient.put("${session.baseUrl}/api/assets/$id/edits") {
            header("x-api-key", session.apiKey)
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return Json.decodeFromString(response.bodyAsText())
    }

    internal suspend fun deleteAssetEdits(id: String) {
        val session = requestSession()
        val response = httpClient.delete("${session.baseUrl}/api/assets/$id/edits") {
            header("x-api-key", session.apiKey)
        }
        check(response.status == HttpStatusCode.NoContent)
    }

    suspend fun getAssetEdits(id: String): AssetEditsResponse {
        val session = requestSession()
        return httpClient.get("${session.baseUrl}/api/assets/$id/edits") {
            header("x-api-key", session.apiKey)
        }.body()
    }

}

private val cropSourceJson = Json { ignoreUnknownKeys = true }

private data class RequestSession(
    val baseUrl: String,
    val apiKey: String
)

internal fun memoryDateQuery(forDate: LocalDate): String = forDate.toString()

internal fun SearchSuggestionRequest.toQueryParameters(): List<Pair<String, String>> {
    val normalized = normalized()
    return buildList {
        add("type" to normalized.type.apiValue)
        add("includeNull" to "true")
        normalized.country?.let { add("country" to it) }
        normalized.state?.let { add("state" to it) }
        normalized.make?.let { add("make" to it) }
        normalized.model?.let { add("model" to it) }
    }
}

private val SearchSuggestionType.apiValue: String
    get() = when (this) {
        SearchSuggestionType.COUNTRY -> "country"
        SearchSuggestionType.STATE -> "state"
        SearchSuggestionType.CITY -> "city"
        SearchSuggestionType.CAMERA_MAKE -> "camera-make"
        SearchSuggestionType.CAMERA_MODEL -> "camera-model"
        SearchSuggestionType.LENS_MODEL -> "camera-lens-model"
    }

@Serializable
internal data class FavoritesSearchRequest(
    val isFavorite: Boolean = true,
    val order: String = "desc",
    val page: Int = 1,
    val size: Int = 50,
    val withStacked: Boolean = true
)

@Serializable
private data class PersonAssetsSearchRequest(
    val personIds: List<String>,
    val page: Int = 1,
    val size: Int = 250
)

@Serializable
internal data class AlbumAssetsSearchRequest(
    val albumIds: List<String>,
    val order: String = "desc",
    val page: Int = 1,
    val size: Int = 250
)

private fun isTimelineMonthKey(key: String): Boolean {
    if (key.length < 7 || key[4] != '-' || !key.take(4).all { it in '0'..'9' }) return false
    if (key.length == 7) return LocalDate.parseOrNull("$key-01") != null
    if (key.length == 10) return LocalDate.parseOrNull(key) != null
    if (key.length < 19 || (key[10] != 'T' && key[10] != ' ')) return false
    // Validate the full timestamp but keep the catalog key unchanged for Room and requests.
    val timestamp = if (key[10] == ' ') key.replaceRange(10, 11, "T") else key
    return Instant.parseOrNull(timestamp) != null || Instant.parseOrNull("${timestamp}Z") != null
}
