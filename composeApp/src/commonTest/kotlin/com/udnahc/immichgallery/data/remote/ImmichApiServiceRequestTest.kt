package com.udnahc.immichgallery.data.remote

import com.udnahc.immichgallery.data.model.toRequest
import com.udnahc.immichgallery.data.model.validatedEdits
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.domain.model.AssetCrop
import com.udnahc.immichgallery.domain.model.toDetail
import com.udnahc.immichgallery.test.TestSettings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.JsonConvertException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ImmichApiServiceRequestTest {
    @Test
    fun timelineRequestsUseTimelineVisibilityAndStacksWithSessionAuth() = runTest {
        val requests = mutableListOf<RequestSnapshot>()
        val catalogKey = "2026-01-01T00:00:00.000+05:30"
        val bucket = "$catalogKey/reserved value"
        val engine = MockEngine { request ->
            requests += RequestSnapshot(
                path = request.url.encodedPath,
                timeBucket = request.url.parameters["timeBucket"],
                withStacked = request.url.parameters["withStacked"],
                visibility = request.url.parameters["visibility"],
                apiKey = request.headers["x-api-key"]
            )
            respond(
                content = when (request.url.encodedPath) {
                    "/api/server/version" -> """{"major":1,"minor":142,"patch":0}"""
                    "/api/timeline/buckets" -> """[{"timeBucket":"$catalogKey","count":1}]"""
                    "/api/timeline/bucket" -> timelineBucketResponse
                    else -> error("Unexpected request ${request.url.encodedPath}")
                },
                headers = jsonHeaders
            )
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        try {
            assertEquals(catalogKey, service.getTimelineBuckets().single().timeBucket)
            assertEquals(2, service.getTimelineBucket(bucket).single().stack?.assetCount)
        } finally {
            client.close()
        }

        val timelineRequests = requests.filter { it.path.startsWith("/api/timeline") }
        assertEquals(
            listOf("/api/timeline/buckets", "/api/timeline/bucket"),
            timelineRequests.map { it.path }
        )
        timelineRequests.forEach {
            assertEquals("true", it.withStacked)
            assertEquals("timeline", it.visibility)
            assertEquals("api-key", it.apiKey)
        }
        assertNull(timelineRequests[0].timeBucket)
        assertEquals(bucket, timelineRequests[1].timeBucket)
    }

    @Test
    fun timelineBucketNormalizesCaptureTimesAndRejectsMalformedNonemptyDates() = runTest {
        val utc = "2026-01-01T00:30:00.123456Z"
        val localExifTime = "2025-12-31T18:30:00.123456"
        var timestamp = utc
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> """{"major":3,"minor":4,"patch":0}"""
                "/api/timeline/bucket" -> timelineBucketResponse.replace(
                    """"fileCreatedAt":["2026-01-01T00:00:00Z"]""",
                    """"fileCreatedAt":["$timestamp"]"""
                )
                "/api/assets/asset-1" -> """{
                    "id":"asset-1",
                    "fileCreatedAt":"$utc",
                    "exifInfo":{"dateTimeOriginal":"$localExifTime"}
                }"""
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        try {
            for (spelling in listOf(
                utc,
                "2026-01-01T00:30:00.123456",
                "2026-01-01 00:30:00.123456",
                "2026-01-01T06:00:00.123456+05:30",
                "${localExifTime}-06:00"
            )) {
                timestamp = spelling
                assertEquals(utc, service.getTimelineBucket("2026-01").single().fileCreatedAt, spelling)
            }

            timestamp = ""
            assertEquals("", service.getTimelineBucket("2026-01").single().fileCreatedAt)
            for (malformed in listOf("2026-01-01", "2026-13-01T00:30:00")) {
                timestamp = malformed
                val failure = assertFailsWith<TimelineApiCompatibilityException> {
                    service.getTimelineBucket("2026-01")
                }
                assertEquals("/api/timeline/bucket", failure.endpoint)
                assertEquals("3.4.0", failure.serverVersion)
                assertEquals(TimelineCompatibilityCategory.SHAPE, failure.category)
            }

            val detail = service.getAssetInfo("asset-1").toDetail("https://immich.example")
            assertEquals(localExifTime, detail.dateTime)
        } finally {
            client.close()
        }
    }

    @Test
    fun timelineBucketRejectsDuplicateOrBlankSelectedIds() = runTest {
        val row = Json.parseToJsonElement(timelineBucketResponse).jsonObject
        val duplicateRows = row.mapValues { (_, column) -> JsonArray(column.jsonArray + column.jsonArray) }
        var responseBody = JsonObject(duplicateRows)
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> """{"major":3,"minor":4,"patch":0}"""
                "/api/timeline/bucket" -> responseBody.toString()
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(body, headers = jsonHeaders)
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        try {
            val duplicate = assertFailsWith<TimelineApiCompatibilityException> { service.getTimelineBucket("2026-01") }
            assertEquals(TimelineCompatibilityCategory.SHAPE, duplicate.category)

            responseBody = JsonObject(row + ("id" to JsonArray(listOf(JsonPrimitive(" ")))))
            val blank = assertFailsWith<TimelineApiCompatibilityException> { service.getTimelineBucket("2026-01") }
            assertEquals(TimelineCompatibilityCategory.SHAPE, blank.category)

            responseBody = JsonObject(
                duplicateRows + ("visibility" to JsonArray(listOf(JsonPrimitive("timeline"), JsonPrimitive("archive"))))
            )
            assertEquals("asset-1", service.getTimelineBucket("2026-01").single().id)
        } finally {
            client.close()
        }
    }

    @Test
    fun detailAssetSearchRequiresItemsAndAcceptsAnExplicitEmptyPage() = runTest {
        var responseBody = """{"assets":{"items":[]}}"""
        val engine = MockEngine { request ->
            assertEquals("/api/search/metadata", request.url.encodedPath)
            respond(responseBody, headers = jsonHeaders)
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        try {
            assertEquals(emptyList(), service.getAlbumAssets("album-1").assets.items)
            assertEquals(emptyList(), service.getPersonAssets("person-1").assets.items)

            for (malformed in listOf(
                """{"assets":{}}""",
                """{"assets":{"items":null}}""",
                """{"assets":{"items":{}}}"""
            )) {
                responseBody = malformed
                assertFailsWith<JsonConvertException>(malformed) { service.getAlbumAssets("album-1") }
                assertFailsWith<JsonConvertException>(malformed) { service.getPersonAssets("person-1") }
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun clearingAnInFlightVersionLookupForcesAFreshOriginSpecificRead() = runTest {
        val firstVersion = CompletableDeferred<Unit>()
        val releaseVersion = CompletableDeferred<Unit>()
        val origins = mutableListOf<String>()
        val engine = MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/server/version" -> {
                    origins += request.url.host
                    if (firstVersion.complete(Unit)) releaseVersion.await()
                    val major = if (request.url.host == "other.example") 3 else 2
                    """{"major":$major,"minor":0,"patch":0}"""
                }
                "/api/timeline/bucket" -> overlongStackTimelineBucketResponse
                else -> error("Unexpected Timeline request")
            }
            respond(body, headers = jsonHeaders)
        }
        val config = configuration()
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, config)
        suspend fun reportedVersion() = assertFailsWith<TimelineApiCompatibilityException> {
            service.getTimelineBucket("bucket")
        }.serverVersion
        try {
            val inFlight = async { reportedVersion() }
            firstVersion.await()
            val clear = async(start = CoroutineStart.UNDISPATCHED) { service.clearSessionState() }
            try {
                assertFalse(clear.isCompleted)
            } finally {
                releaseVersion.complete(Unit)
            }
            assertEquals("2.0.0", inFlight.await())
            clear.await()
            assertEquals("2.0.0", reportedVersion())
            assertEquals("2.0.0", reportedVersion())
            config.replaceSession("https://other.example", "other-key")
            assertEquals("3.0.0", reportedVersion())
            assertEquals(listOf("immich.example", "immich.example", "other.example"), origins)
        } finally {
            client.close()
        }
    }

    @Test
    fun peopleRequestIncludesHiddenPeople() = runTest {
        var requestSnapshot: RequestSnapshot? = null
        val engine = MockEngine { request ->
            requestSnapshot = RequestSnapshot(
                path = request.url.encodedPath,
                page = request.url.parameters["page"],
                size = request.url.parameters["size"],
                withHidden = request.url.parameters["withHidden"]
            )
            respond("""{"people":[],"total":0,"hidden":0,"hasNextPage":false}""", headers = jsonHeaders)
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        try {
            service.getPeople(page = 2, size = 50)
        } finally {
            client.close()
        }

        val snapshot = requireNotNull(requestSnapshot)
        assertEquals("/api/people", snapshot.path)
        assertEquals("2", snapshot.page)
        assertEquals("50", snapshot.size)
        assertEquals("true", snapshot.withHidden)
    }

    @Test
    fun timelineOverlongStackTupleFailsAsSanitizedShapeCompatibilityError() = runTest {
        val secretBucket = "2026-01/private-bucket-token"
        val engine = MockEngine { request ->
            respond(
                content = when (request.url.encodedPath) {
                    "/api/server/version" -> """{"major":1,"minor":142,"patch":0}"""
                    "/api/timeline/bucket" -> overlongStackTimelineBucketResponse
                    else -> error("Unexpected request ${request.url.encodedPath}")
                },
                headers = jsonHeaders
            )
        }
        val client = HttpClientFactory.create(engine)
        val service = ImmichApiService(client, configuration())
        val error = try {
            assertFailsWith<TimelineApiCompatibilityException> {
                service.getTimelineBucket(secretBucket)
            }
        } finally {
            client.close()
        }

        assertEquals(TimelineCompatibilityCategory.SHAPE, error.category)
        assertEquals("/api/timeline/bucket", error.endpoint)
        assertFalse(error.message.orEmpty().contains(secretBucket))
        assertFalse(error.message.orEmpty().contains("extra-secret"))
    }

    @Test
    fun editorRequestsPreserveOrderAndWriteOnlyActionAndParameters() = runTest {
        val transforms = """
            {"id":"m1","action":"mirror","parameters":{"axis":"vertical"}},
            {"id":"r","action":"rotate","parameters":{"angle":270}},
            {"id":"m2","action":"mirror","parameters":{"axis":"horizontal"}}
        """
        val crop = """{"id":"c","action":"crop","parameters":{"x":4,"y":8,"width":30,"height":60}}"""
        val requests = mutableListOf<String>()
        val bodies = mutableListOf<JsonObject>()
        val client = HttpClientFactory.create(MockEngine { request ->
            assertEquals("api-key", request.headers["x-api-key"])
            assertEquals("immich.example", request.url.host)
            requests += "${request.method.value} ${request.url.encodedPath}"
            if (request.method == HttpMethod.Put) {
                val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                bodies += Json.parseToJsonElement(body).jsonObject
            }
            when {
                request.url.encodedPath == "/api/api-keys/me" ->
                    respond("""{"permissions":["all"],"name":"unused"}""", headers = jsonHeaders)
                request.method == HttpMethod.Delete -> respond("", HttpStatusCode.NoContent)
                else -> respond("""{"assetId":"a","edits":[$crop,$transforms]}""", headers = jsonHeaders)
            }
        })
        val service = ImmichApiService(client, configuration())
        try {
            assertEquals(setOf("all"), service.getKeyPermissions())
            val original = service.getEditableEdits("a").validatedEdits("a", 100, 200)
            val recrop = original.copy(crop = AssetCrop(14, 8, 30, 60))
            service.putAssetEdits("a", recrop.toRequest())
            service.putAssetEdits("a", original.copy(crop = null).toRequest())
            service.deleteAssetEdits("a")
        } finally {
            client.close()
        }
        assertEquals(listOf(
            "GET /api/api-keys/me", "GET /api/assets/a/edits", "PUT /api/assets/a/edits",
            "PUT /api/assets/a/edits", "DELETE /api/assets/a/edits"
        ), requests)
        val remaining = """
            {"action":"mirror","parameters":{"axis":"vertical"}},
            {"action":"rotate","parameters":{"angle":270}},
            {"action":"mirror","parameters":{"axis":"horizontal"}}
        """
        assertEquals(Json.parseToJsonElement("""{"edits":[
            {"action":"crop","parameters":{"x":14,"y":8,"width":30,"height":60}},$remaining
        ]}"""), bodies.first())
        assertEquals(Json.parseToJsonElement("""{"edits":[$remaining]}"""), bodies.last())
    }

    private fun configuration(): ServerConfigRepository =
        ServerConfigRepository(TestSettings()).apply {
            replaceSession("https://immich.example", "api-key")
        }

    private data class RequestSnapshot(
        val path: String,
        val page: String? = null,
        val size: String? = null,
        val timeBucket: String? = null,
        val withStacked: String? = null,
        val visibility: String? = null,
        val apiKey: String? = null,
        val withHidden: String? = null
    )

    private companion object {
        val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        const val timelineBucketResponse = """{
            "createdAt":["2026-01-01T00:00:00Z"],
            "duration":[null],
            "id":["asset-1"],
            "isImage":[true],
            "fileCreatedAt":["2026-01-01T00:00:00Z"],
            "isFavorite":[false],
            "isTrashed":[false],
            "livePhotoVideoId":[null],
            "localOffsetHours":[5.5],
            "ownerId":["owner-1"],
            "projectionType":[""],
            "thumbhash":[null],
            "ratio":[1.5],
            "stack":[["stack-1","2"]],
            "visibility":["timeline"]
        }"""
        const val overlongStackTimelineBucketResponse = """{
            "createdAt":["2026-01-01T00:00:00Z"],
            "duration":[null],
            "id":["asset-1"],
            "isImage":[true],
            "fileCreatedAt":["2026-01-01T00:00:00Z"],
            "isFavorite":[false],
            "isTrashed":[false],
            "livePhotoVideoId":[null],
            "localOffsetHours":[5.5],
            "ownerId":["owner-1"],
            "projectionType":[""],
            "thumbhash":[null],
            "ratio":[1.5],
            "stack":[["stack-1","2","extra-secret"]],
            "visibility":["timeline"]
        }"""
    }
}
