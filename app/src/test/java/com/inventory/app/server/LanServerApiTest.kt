package com.inventory.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LanServerApiTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private lateinit var blobStore: LocalMediaBlobStore
    private lateinit var importCoordinator: HomeboxImportCoordinator
    private lateinit var pairingManager: PairingManager
    private lateinit var thumbGenerator: ThumbnailGenerator
    private var now = 1_000_000L
    private val json = Json { ignoreUnknownKeys = true }

    private val staticAssets = mapOf(
        "index.html" to LanUiAsset("<!doctype html><html><body>Inventory</body></html>".toByteArray(), "text/html; charset=utf-8"),
        "app.js" to LanUiAsset("console.log('ready');".toByteArray(), "application/javascript; charset=utf-8"),
    )

    private val assetProvider = LanUiAssetProvider { path -> staticAssets[path] }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        now = 1_000_000L
        repository = RoomInventoryRepository(db) { now }
        blobStore = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("media"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
            minFreeBytes = 0L,
        )
        thumbGenerator = object : ThumbnailGenerator {
            override suspend fun generate(
                sourceFile: File,
                thumbOutputFile: File,
                kind: AttachmentKind,
                mimeType: String,
            ): MediaMetadata {
                thumbOutputFile.parentFile?.mkdirs()
                thumbOutputFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
                return MediaMetadata(
                    thumbnailFile = thumbOutputFile,
                    width = 640,
                    height = 480,
                    durationMs = if (kind == AttachmentKind.VIDEO) 12_345L else null,
                )
            }
        }
        importCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = thumbGenerator,
            tempDir = tempFolder.newFolder("import-staging"),
            clock = { now },
        )
        pairingManager = PairingManager(
            repository = repository,
            clock = { now },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun testServer(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                inventoryServerModule(
                    repository = repository,
                    blobStore = blobStore,
                    importCoordinator = importCoordinator,
                    pairingManager = pairingManager,
                    thumbnailGenerator = thumbGenerator,
                    lanUiAssetProvider = assetProvider,
                    clock = { now },
                )
            }
            block()
        }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.pairClient(
        label: String = "Test Browser",
    ): Pair<String, String> {
        val pin = pairingManager.currentPin().pin
        val response = client.post("/api/v1/auth/pair") {
            contentType(ContentType.Application.Json)
            setBody("""{"pin":"$pin","clientLabel":"$label"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val obj = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val token = obj["token"]!!.jsonPrimitive.content
        val sessionId = obj["sessionId"]!!.jsonPrimitive.content
        return token to sessionId
    }

    @Test
    fun `health endpoint is public and protected endpoints reject unauthenticated requests with 401`() =
        testServer {
            val health = client.get("/api/v1/health")
            assertEquals(HttpStatusCode.OK, health.status)
            val healthJson = json.parseToJsonElement(health.bodyAsText()).jsonObject
            assertEquals("ok", healthJson["status"]!!.jsonPrimitive.content)
            assertEquals("1", healthJson["version"]!!.jsonPrimitive.content)
            assertEquals(now, healthJson["serverTime"]!!.jsonPrimitive.long)

            val protectedPaths = listOf(
                "/api/v1/items",
                "/api/v1/locations",
                "/api/v1/labels",
                "/api/v1/auth/sessions",
                "/api/v1/stats",
            )
            for (path in protectedPaths) {
                val resp = client.get(path)
                assertEquals("Expected 401 for $path", HttpStatusCode.Unauthorized, resp.status)
            }

            // Static UI is public and guards against path traversal.
            val indexResp = client.get("/")
            assertEquals(HttpStatusCode.OK, indexResp.status)
            assertTrue(indexResp.bodyAsText().contains("Inventory"))

            val traversal = client.get("/..%2F..%2Fetc/passwd")
            assertTrue(traversal.status == HttpStatusCode.BadRequest || traversal.status == HttpStatusCode.NotFound)
        }

    @Test
    fun `pairing with valid PIN returns bearer token and sets HttpOnly SameSite=Strict cookie`() =
        testServer {
            val pin = pairingManager.currentPin().pin
            assertEquals(6, pin.length)
            assertTrue(pin.all { it.isDigit() })

            val pairResp = client.post("/api/v1/auth/pair") {
                contentType(ContentType.Application.Json)
                setBody("""{"pin":"$pin","clientLabel":"MacBook Chrome"}""")
            }
            assertEquals(HttpStatusCode.OK, pairResp.status)

            val body = json.parseToJsonElement(pairResp.bodyAsText()).jsonObject
            val token = body["token"]!!.jsonPrimitive.content
            assertTrue(token.length >= 32)
            assertNotNull(body["sessionId"]?.jsonPrimitive?.content)
            assertEquals("MacBook Chrome", body["session"]!!.jsonObject["label"]!!.jsonPrimitive.content)

            val setCookie = pairResp.headers[HttpHeaders.SetCookie] ?: ""
            assertTrue("Expected inv_session cookie, got: $setCookie", setCookie.contains("inv_session=$token"))
            assertTrue("Expected HttpOnly, got: $setCookie", setCookie.contains("HttpOnly", ignoreCase = true))
            assertTrue("Expected SameSite=Strict, got: $setCookie", setCookie.contains("SameSite=Strict", ignoreCase = true))
            assertTrue("Expected Path=/, got: $setCookie", setCookie.contains("Path=/", ignoreCase = true))

            // Raw token is never stored in repository; only SHA-256 hash is persisted.
            val hashed = PairingManager.hashToken(token)
            assertNotNull(repository.findActiveSessionByTokenHash(hashed))
            assertEquals(null, repository.findActiveSessionByTokenHash(token))

            // Both Bearer header and cookie authenticate protected routes.
            val bearerResp = client.get("/api/v1/items") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, bearerResp.status)

            val cookieResp = client.get("/api/v1/items") {
                header(HttpHeaders.Cookie, "inv_session=$token")
            }
            assertEquals(HttpStatusCode.OK, cookieResp.status)

            // Expired PIN is rejected.
            now += PairingManager.DEFAULT_PIN_TTL_MS + 1L
            val expiredResp = client.post("/api/v1/auth/pair") {
                contentType(ContentType.Application.Json)
                setBody("""{"pin":"$pin","clientLabel":"Late Device"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, expiredResp.status)
        }

    @Test
    fun `five failed PIN attempts lock out client IP with 429`() =
        testServer {
            val validPin = pairingManager.currentPin().pin
            val wrongPin = if (validPin == "000000") "999999" else "000000"

            repeat(4) { attempt ->
                val resp = client.post("/api/v1/auth/pair") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"pin":"$wrongPin","clientLabel":"Attacker $attempt"}""")
                }
                assertEquals("Attempt ${attempt + 1} should return 401", HttpStatusCode.Unauthorized, resp.status)
            }

            val fifth = client.post("/api/v1/auth/pair") {
                contentType(ContentType.Application.Json)
                setBody("""{"pin":"$wrongPin","clientLabel":"Attacker 5"}""")
            }
            assertEquals(HttpStatusCode.TooManyRequests, fifth.status)
            assertNotNull(fifth.headers[HttpHeaders.RetryAfter])

            // Even the valid PIN is rejected while locked out.
            val duringLockout = client.post("/api/v1/auth/pair") {
                contentType(ContentType.Application.Json)
                setBody("""{"pin":"$validPin","clientLabel":"Legit User"}""")
            }
            assertEquals(HttpStatusCode.TooManyRequests, duringLockout.status)

            // After 5 minutes, lockout lifts and valid PIN succeeds.
            now += PairingManager.DEFAULT_LOCKOUT_MS + 1L
            pairingManager.regeneratePin()
            val newPin = pairingManager.currentPin().pin
            val afterLockout = client.post("/api/v1/auth/pair") {
                contentType(ContentType.Application.Json)
                setBody("""{"pin":"$newPin","clientLabel":"Legit User"}""")
            }
            assertEquals(HttpStatusCode.OK, afterLockout.status)
        }

    @Test
    fun `revoking session immediately invalidates bearer token and cookie`() =
        testServer {
            val (tokenA, sessionA) = pairClient("Laptop A")
            val (tokenB, sessionB) = pairClient("Laptop B")

            val listResp = client.get("/api/v1/auth/sessions") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
            }
            assertEquals(HttpStatusCode.OK, listResp.status)
            val sessions = json.parseToJsonElement(listResp.bodyAsText()).jsonObject["sessions"]!!.jsonArray
            assertEquals(2, sessions.size)

            // Revoke session B via DELETE.
            val revokeResp = client.delete("/api/v1/auth/sessions/$sessionB") {
                header(HttpHeaders.Authorization, "Bearer $tokenA")
            }
            assertEquals(HttpStatusCode.NoContent, revokeResp.status)

            // Session B fails immediately with both bearer header and cookie.
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/items") {
                    header(HttpHeaders.Authorization, "Bearer $tokenB")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/items") {
                    header(HttpHeaders.Cookie, "inv_session=$tokenB")
                }.status,
            )

            // Logout revokes caller's own session A and clears cookie.
            val logoutResp = client.post("/api/v1/auth/logout") {
                header(HttpHeaders.Cookie, "inv_session=$tokenA")
            }
            assertEquals(HttpStatusCode.NoContent, logoutResp.status)
            val clearedCookie = logoutResp.headers[HttpHeaders.SetCookie] ?: ""
            assertTrue(clearedCookie.contains("inv_session="))
            assertTrue(clearedCookie.contains("Max-Age=0", ignoreCase = true))

            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/auth/sessions") {
                    header(HttpHeaders.Authorization, "Bearer $tokenA")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.delete("/api/v1/auth/sessions/$sessionA") {
                    header(HttpHeaders.Authorization, "Bearer $tokenA")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/items") {
                    header(HttpHeaders.Authorization, "Bearer $tokenA")
                }.status,
            )
        }

    @Test
    fun `items locations labels CRUD and bulk item actions work end to end`() =
        testServer {
            val (token, _) = pairClient()
            val auth = "Bearer $token"

            // Locations CRUD (parent + child).
            val locParentResp = client.post("/api/v1/locations") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Garage","description":"Main garage"}""")
            }
            assertEquals(HttpStatusCode.Created, locParentResp.status)
            val garageId = json.parseToJsonElement(locParentResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            val locChildResp = client.post("/api/v1/locations") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"parentId":"$garageId","name":"Shelf A"}""")
            }
            assertEquals(HttpStatusCode.Created, locChildResp.status)
            val shelfAId = json.parseToJsonElement(locChildResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            // Labels CRUD.
            val labelResp = client.post("/api/v1/labels") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Power Tools","colorHex":"#FF5722"}""")
            }
            assertEquals(HttpStatusCode.Created, labelResp.status)
            val labelId = json.parseToJsonElement(labelResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            val labelPatch = client.patch("/api/v1/labels/$labelId") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Tools","colorHex":"#2196F3"}""")
            }
            assertEquals(HttpStatusCode.OK, labelPatch.status)
            assertEquals("Tools", json.parseToJsonElement(labelPatch.bodyAsText()).jsonObject["name"]!!.jsonPrimitive.content)

            // Items CRUD.
            val item1Resp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody(
                    """{
                        "name":"Cordless Drill",
                        "locationId":"$garageId",
                        "quantity":2,
                        "manufacturer":"DeWalt",
                        "purchasePriceCents":19900,
                        "customFields":{"voltage":"20V"},
                        "labelIds":["$labelId"]
                    }""",
                )
            }
            assertEquals(HttpStatusCode.Created, item1Resp.status)
            val item1Id = json.parseToJsonElement(item1Resp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            val item2Resp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Circular Saw","locationId":"$garageId"}""")
            }
            assertEquals(HttpStatusCode.Created, item2Resp.status)
            val item2Id = json.parseToJsonElement(item2Resp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            // GET detail + search.
            val detailResp = client.get("/api/v1/items/$item1Id") {
                header(HttpHeaders.Authorization, auth)
            }
            assertEquals(HttpStatusCode.OK, detailResp.status)
            val detailObj = json.parseToJsonElement(detailResp.bodyAsText()).jsonObject
            assertEquals("Cordless Drill", detailObj["name"]!!.jsonPrimitive.content)
            assertEquals("20V", detailObj["customFields"]!!.jsonObject["voltage"]!!.jsonPrimitive.content)
            assertEquals(1, detailObj["labels"]!!.jsonArray.size)

            val searchResp = client.get("/api/v1/items?q=DeWalt") {
                header(HttpHeaders.Authorization, auth)
            }
            assertEquals(HttpStatusCode.OK, searchResp.status)
            assertEquals(1, json.parseToJsonElement(searchResp.bodyAsText()).jsonObject["items"]!!.jsonArray.size)

            // PATCH item.
            val patchItemResp = client.patch("/api/v1/items/$item1Id") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Brushless Drill","quantity":3}""")
            }
            assertEquals(HttpStatusCode.OK, patchItemResp.status)
            assertEquals(3, json.parseToJsonElement(patchItemResp.bodyAsText()).jsonObject["quantity"]!!.jsonPrimitive.int)

            // Bulk move, add label, remove label, archive.
            val bulkMove = client.post("/api/v1/items/bulk") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"itemIds":["$item1Id","$item2Id"],"action":"MOVE_LOCATION","locationId":"$shelfAId"}""")
            }
            assertEquals(HttpStatusCode.OK, bulkMove.status)
            assertEquals(2, json.parseToJsonElement(bulkMove.bodyAsText()).jsonObject["affectedCount"]!!.jsonPrimitive.int)

            val bulkAddLabel = client.post("/api/v1/items/bulk") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"itemIds":["$item2Id"],"action":"ADD_LABEL","labelId":"$labelId"}""")
            }
            assertEquals(HttpStatusCode.OK, bulkAddLabel.status)

            val locsResp = client.get("/api/v1/locations") {
                header(HttpHeaders.Authorization, auth)
            }
            assertEquals(HttpStatusCode.OK, locsResp.status)
            val locsArray = json.parseToJsonElement(locsResp.bodyAsText()).jsonObject["locations"]!!.jsonArray
            val shelfObj = locsArray.first { it.jsonObject["id"]!!.jsonPrimitive.content == shelfAId }.jsonObject
            assertEquals(2, shelfObj["itemCount"]!!.jsonPrimitive.int)

            val bulkArchive = client.post("/api/v1/items/bulk") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"itemIds":["$item1Id"],"action":"SET_ARCHIVED","archived":true}""")
            }
            assertEquals(HttpStatusCode.OK, bulkArchive.status)
            val archivedItem = json.parseToJsonElement(
                client.get("/api/v1/items/$item1Id") { header(HttpHeaders.Authorization, auth) }.bodyAsText(),
            ).jsonObject
            assertTrue(archivedItem["archived"]!!.jsonPrimitive.boolean)

            val bulkRemoveLabel = client.post("/api/v1/items/bulk") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"itemIds":["$item2Id"],"action":"REMOVE_LABEL","labelId":"$labelId"}""")
            }
            assertEquals(HttpStatusCode.OK, bulkRemoveLabel.status)
            val item2AfterRemove = json.parseToJsonElement(
                client.get("/api/v1/items/$item2Id") { header(HttpHeaders.Authorization, auth) }.bodyAsText(),
            ).jsonObject
            assertEquals(0, item2AfterRemove["labels"]!!.jsonArray.size)

            // Deleting non-empty location returns 409 Conflict.
            val delNonEmpty = client.delete("/api/v1/locations/$shelfAId") {
                header(HttpHeaders.Authorization, auth)
            }
            assertEquals(HttpStatusCode.Conflict, delNonEmpty.status)

            // Bulk delete items, then delete locations & label.
            val bulkDelete = client.post("/api/v1/items/bulk") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"itemIds":["$item1Id","$item2Id"],"action":"DELETE"}""")
            }
            assertEquals(HttpStatusCode.OK, bulkDelete.status)
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/locations/$shelfAId") { header(HttpHeaders.Authorization, auth) }.status)
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/locations/$garageId") { header(HttpHeaders.Authorization, auth) }.status)
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/labels/$labelId") { header(HttpHeaders.Authorization, auth) }.status)

            val stats = json.parseToJsonElement(
                client.get("/api/v1/stats") { header(HttpHeaders.Authorization, auth) }.bodyAsText(),
            ).jsonObject
            assertEquals(0, stats["itemCount"]!!.jsonPrimitive.int)
        }

    @Test
    fun `multipart attachment upload stores blob and content endpoint serves HTTP 206 Partial Content Range and ETag`() =
        testServer {
            val (token, _) = pairClient()
            val auth = "Bearer $token"

            val itemResp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Camera Drone"}""")
            }
            val itemId = json.parseToJsonElement(itemResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            val payload = ByteArray(1024) { (it % 256).toByte() }
            val uploadResp = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append("title", "Flight test")
                            append(
                                "file",
                                payload,
                                Headers.build {
                                    append(HttpHeaders.ContentType, "video/mp4")
                                    append(HttpHeaders.ContentDisposition, """filename="flight.mp4"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, uploadResp.status)
            val att = json.parseToJsonElement(uploadResp.bodyAsText()).jsonObject
            val attId = att["id"]!!.jsonPrimitive.content
            val sha256 = att["sha256"]!!.jsonPrimitive.content
            assertEquals("VIDEO", att["kind"]!!.jsonPrimitive.content)
            assertEquals("Flight test", att["title"]!!.jsonPrimitive.content)
            assertEquals(false, att["isPrimary"]!!.jsonPrimitive.boolean)
            assertTrue(blobStore.fileFor(sha256).isFile)

            // Full content with ETag + Accept-Ranges.
            val fullResp = client.get("/api/v1/attachments/$attId/content") {
                header(HttpHeaders.Cookie, "inv_session=$token")
            }
            assertEquals(HttpStatusCode.OK, fullResp.status)
            assertEquals("\"$sha256\"", fullResp.headers[HttpHeaders.ETag])
            assertEquals("bytes", fullResp.headers[HttpHeaders.AcceptRanges])
            assertEquals("video/mp4", fullResp.contentType()?.withoutParameters()?.toString())
            assertArrayEquals(payload, fullResp.bodyAsBytes())

            // Range request serves 206 Partial Content.
            val rangeResp = client.get("/api/v1/attachments/$attId/content") {
                header(HttpHeaders.Cookie, "inv_session=$token")
                header(HttpHeaders.Range, "bytes=100-199")
            }
            assertEquals(HttpStatusCode.PartialContent, rangeResp.status)
            assertEquals("\"$sha256\"", rangeResp.headers[HttpHeaders.ETag])
            assertEquals("bytes 100-199/1024", rangeResp.headers[HttpHeaders.ContentRange])
            assertArrayEquals(payload.copyOfRange(100, 200), rangeResp.bodyAsBytes())

            // If-None-Match returns 304.
            val notModified = client.get("/api/v1/attachments/$attId/content") {
                header(HttpHeaders.Cookie, "inv_session=$token")
                header(HttpHeaders.IfNoneMatch, "\"$sha256\"")
            }
            assertEquals(HttpStatusCode.NotModified, notModified.status)

            // Thumbnail endpoint works.
            val thumbResp = client.get("/api/v1/attachments/$attId/thumb") {
                header(HttpHeaders.Cookie, "inv_session=$token")
            }
            assertEquals(HttpStatusCode.OK, thumbResp.status)
            assertEquals("image/jpeg", thumbResp.contentType()?.withoutParameters()?.toString())

            // PATCH and DELETE attachment.
            val patchAtt = client.patch("/api/v1/attachments/$attId") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"title":"Updated flight","isPrimary":false}""")
            }
            assertEquals(HttpStatusCode.OK, patchAtt.status)
            assertEquals("Updated flight", json.parseToJsonElement(patchAtt.bodyAsText()).jsonObject["title"]!!.jsonPrimitive.content)

            assertEquals(
                HttpStatusCode.NoContent,
                client.delete("/api/v1/attachments/$attId") { header(HttpHeaders.Authorization, auth) }.status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("/api/v1/attachments/$attId/content") { header(HttpHeaders.Authorization, auth) }.status,
            )
        }

    @Test
    fun `web Homebox import preview and commit endpoints import CSV into inventory`() =
        testServer {
            val (token, _) = pairClient()
            val auth = "Bearer $token"

            val csv = """
                HB.name,HB.location,HB.labels,HB.asset_id,HB.quantity
                Soldering Iron,Home / Workbench,"Electronics, Tools",E-101,1
                Multimeter,Home / Workbench,Electronics,E-102,2
            """.trimIndent()

            val previewResp = client.post("/api/v1/import/homebox/preview") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                csv.toByteArray(Charsets.UTF_8),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "text/csv")
                                    append(HttpHeaders.ContentDisposition, """filename="homebox.csv"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.OK, previewResp.status)
            val preview = json.parseToJsonElement(previewResp.bodyAsText()).jsonObject
            val importToken = preview["importToken"]!!.jsonPrimitive.content
            assertEquals("HOMEBOX_CSV", preview["format"]!!.jsonPrimitive.content)
            assertEquals(2, preview["locationsToCreate"]!!.jsonPrimitive.int)
            assertEquals(2, preview["labelsToCreate"]!!.jsonPrimitive.int)
            assertEquals(2, preview["itemsToCreate"]!!.jsonPrimitive.int)

            // Preview must not mutate repository.
            assertEquals(0, repository.listItems().size)

            val commitResp = client.post("/api/v1/import/homebox/commit") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"importToken":"$importToken","conflictMode":"SKIP"}""")
            }
            assertEquals(HttpStatusCode.OK, commitResp.status)
            val report = json.parseToJsonElement(commitResp.bodyAsText()).jsonObject
            assertEquals("HOMEBOX_CSV", report["format"]!!.jsonPrimitive.content)
            assertEquals("SKIP", report["conflictMode"]!!.jsonPrimitive.content)
            assertEquals(2, report["locationsCreated"]!!.jsonPrimitive.int)
            assertEquals(2, report["labelsCreated"]!!.jsonPrimitive.int)
            assertEquals(2, report["itemsCreated"]!!.jsonPrimitive.int)

            val itemsResp = client.get("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
            }
            assertEquals(HttpStatusCode.OK, itemsResp.status)
            assertEquals(2, json.parseToJsonElement(itemsResp.bodyAsText()).jsonObject["items"]!!.jsonArray.size)
        }

    @Test
    fun `global lockout engages after ten failed PIN attempts across distinct IPs`() =
        kotlinx.coroutines.test.runTest {
            val validPin = pairingManager.currentPin().pin
            val wrongPin = if (validPin == "000000") "999999" else "000000"

            repeat(9) { idx ->
                val result = pairingManager.pair(wrongPin, "Client $idx", "192.168.1.${idx + 10}")
                assertTrue("Expected InvalidPin on global failure ${idx + 1}, got $result", result is PairResult.InvalidPin)
            }

            val tenth = pairingManager.pair(wrongPin, "Client 10", "192.168.1.99")
            assertTrue("Expected RateLimited on 10th global failure, got $tenth", tenth is PairResult.RateLimited)

            val freshIp = pairingManager.pair(validPin, "Legit Client", "192.168.1.200")
            assertTrue("Expected global RateLimited for fresh IP, got $freshIp", freshIp is PairResult.RateLimited)
        }

    @Test
    fun `unauthenticated mutations and percent-encoded API paths are rejected without side effects`() =
        testServer {
            val (token, _) = pairClient()
            val createResp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Protected Item"}""")
            }
            assertEquals(HttpStatusCode.Created, createResp.status)
            val itemId = json.parseToJsonElement(createResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            // Unauthenticated DELETE must return 401 and leave item intact.
            val unauthDelete = client.delete("/api/v1/items/$itemId")
            assertEquals(HttpStatusCode.Unauthorized, unauthDelete.status)
            assertNotNull("Unauthenticated DELETE must not remove item", repository.getItem(itemId))

            // Unauthenticated POST must return 401 and not create an item.
            val unauthCreate = client.post("/api/v1/items") {
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Should Not Exist"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, unauthCreate.status)
            assertEquals(1, repository.listItems().size)

            // Percent-encoded API paths must still be blocked by auth with 401.
            assertEquals(HttpStatusCode.Unauthorized, client.get("/%61pi/v1/items").status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v%31/items").status)
        }

    @Test
    fun `search tolerates typos and looks only at the requested fields`() =
        testServer {
            val (token, _) = pairClient("Search")
            repository.upsertItem(Item(id = "drill", name = "Hammer Drill", purchaseFrom = "Hardware Depot", createdAt = 1, updatedAt = 1))
            suspend fun find(query: String) = client.get("/api/v1/items?$query") { header(HttpHeaders.Cookie, "inv_session=$token") }
            suspend fun count(query: String) = json.parseToJsonElement(find(query).bodyAsText()).jsonObject["items"]!!.jsonArray.size

            assertEquals(1, count("q=hamer"))
            assertEquals(0, count("q=depot"))
            assertEquals(1, count("q=depot&fields=name,purchaseFrom"))
            assertEquals(0, count("q=hammer&fields=notes"))
            assertEquals(1, count("q=hammer&fields="))
            assertEquals(HttpStatusCode.BadRequest, find("q=hammer&fields=secret").status)
        }

    @Test
    fun `active content attachments serve nosniff and attachment disposition`() =
        testServer {
            val (token, _) = pairClient()
            val auth = "Bearer $token"

            val itemResp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Manuals"}""")
            }
            val itemId = json.parseToJsonElement(itemResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            suspend fun upload(filename: String, mime: String, bytes: ByteArray): String {
                val resp = client.post("/api/v1/items/$itemId/attachments") {
                    header(HttpHeaders.Authorization, auth)
                    setBody(
                        MultiPartFormDataContent(
                            formData {
                                append(
                                    "file",
                                    bytes,
                                    Headers.build {
                                        append(HttpHeaders.ContentType, mime)
                                        append(HttpHeaders.ContentDisposition, """filename="$filename"""")
                                    },
                                )
                            },
                        ),
                    )
                }
                assertEquals(HttpStatusCode.Created, resp.status)
                return json.parseToJsonElement(resp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content
            }

            val htmlId = upload("page.html", "text/html", "<script>alert(1)</script>".toByteArray())
            val untypedId = upload("scan", "application/octet-stream", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
            val untyped = repository.getAttachment(untypedId)!!
            assertEquals(AttachmentKind.PHOTO to "image/jpeg", untyped.kind to untyped.mimeType)
            val svgId = upload("icon.svg", "image/svg+xml", "<svg onload='alert(1)'/>".toByteArray())
            val jpgId = upload("photo.jpg", "image/jpeg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))

            for (id in listOf(htmlId, svgId)) {
                val resp = client.get("/api/v1/attachments/$id/content") {
                    header(HttpHeaders.Cookie, "inv_session=$token")
                }
                assertEquals(HttpStatusCode.OK, resp.status)
                assertEquals("nosniff", resp.headers["X-Content-Type-Options"])
                val disposition = resp.headers[HttpHeaders.ContentDisposition].orEmpty()
                assertTrue("Expected attachment disposition, got: $disposition", disposition.startsWith("attachment;"))
            }

            val jpgResp = client.get("/api/v1/attachments/$jpgId/content") {
                header(HttpHeaders.Cookie, "inv_session=$token")
            }
            assertEquals(HttpStatusCode.OK, jpgResp.status)
            assertEquals("nosniff", jpgResp.headers["X-Content-Type-Options"])
            val jpgDisposition = jpgResp.headers[HttpHeaders.ContentDisposition].orEmpty()
            assertTrue("Expected inline disposition for jpeg, got: $jpgDisposition", jpgDisposition.startsWith("inline;"))
        }

    @Test
    fun `delete all sessions revokes every session and clears cookie`() =
        testServer {
            val (tokenA, _) = pairClient("Laptop A")
            val (tokenB, _) = pairClient("Laptop B")

            val revokeAll = client.delete("/api/v1/auth/sessions") {
                header(HttpHeaders.Cookie, "inv_session=$tokenA")
            }
            assertEquals(HttpStatusCode.NoContent, revokeAll.status)
            val clearedCookie = revokeAll.headers[HttpHeaders.SetCookie].orEmpty()
            assertTrue(clearedCookie.contains("inv_session="))
            assertTrue(clearedCookie.contains("Max-Age=0", ignoreCase = true))

            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/items") { header(HttpHeaders.Authorization, "Bearer $tokenA") }.status,
            )
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.get("/api/v1/items") { header(HttpHeaders.Authorization, "Bearer $tokenB") }.status,
            )
        }

    @Test
    fun `setting isPrimary true on non-photo attachment returns 400 and first photo auto-promotes`() =
        testServer {
            val (token, _) = pairClient()
            val auth = "Bearer $token"

            val itemResp = client.post("/api/v1/items") {
                header(HttpHeaders.Authorization, auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Router"}""")
            }
            val itemId = json.parseToJsonElement(itemResp.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            // POST multipart PDF with isPrimary=true must fail with 400.
            val badPdfUpload = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append("isPrimary", "true")
                            append(
                                "file",
                                "%PDF-1.4".toByteArray(),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "application/pdf")
                                    append(HttpHeaders.ContentDisposition, """filename="manual.pdf"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.BadRequest, badPdfUpload.status)

            // Upload PDF and video normally (isPrimary defaults to false).
            val pdfUpload = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                "%PDF-1.4".toByteArray(),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "application/pdf")
                                    append(HttpHeaders.ContentDisposition, """filename="manual.pdf"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, pdfUpload.status)
            val pdfObj = json.parseToJsonElement(pdfUpload.bodyAsText()).jsonObject
            val pdfId = pdfObj["id"]!!.jsonPrimitive.content
            assertEquals(false, pdfObj["isPrimary"]!!.jsonPrimitive.boolean)

            val videoUpload = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                byteArrayOf(1, 2, 3, 4),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "video/mp4")
                                    append(HttpHeaders.ContentDisposition, """filename="demo.mp4"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, videoUpload.status)
            val videoId = json.parseToJsonElement(videoUpload.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content

            // PATCH PDF and video to isPrimary=true must fail with 400.
            for (id in listOf(pdfId, videoId)) {
                val patchBad = client.patch("/api/v1/attachments/$id") {
                    header(HttpHeaders.Authorization, auth)
                    contentType(ContentType.Application.Json)
                    setBody("""{"isPrimary":true}""")
                }
                assertEquals(HttpStatusCode.BadRequest, patchBad.status)
            }

            // First uploaded photo auto-promotes to primary; second does not.
            val photo1 = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "image/jpeg")
                                    append(HttpHeaders.ContentDisposition, """filename="front.jpg"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, photo1.status)
            assertTrue(json.parseToJsonElement(photo1.bodyAsText()).jsonObject["isPrimary"]!!.jsonPrimitive.boolean)

            val photo2 = client.post("/api/v1/items/$itemId/attachments") {
                header(HttpHeaders.Authorization, auth)
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "image/png")
                                    append(HttpHeaders.ContentDisposition, """filename="back.png"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, photo2.status)
            assertEquals(false, json.parseToJsonElement(photo2.bodyAsText()).jsonObject["isPrimary"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun `attachments over 50 MiB upload successfully`() =
        testServer {
            val (token, _) = pairClient()
            repository.upsertItem(com.inventory.app.model.Item(id = "big", name = "Big", createdAt = now, updatedAt = now))
            val size = 51 * 1024 * 1024
            val response = client.post("/api/v1/items/big/attachments") {
                header(HttpHeaders.Authorization, "Bearer $token")
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append(
                                "file",
                                ByteArray(size),
                                Headers.build {
                                    append(HttpHeaders.ContentType, "video/mp4")
                                    append(HttpHeaders.ContentDisposition, """filename="long.mp4"""")
                                },
                            )
                        },
                    ),
                )
            }
            assertEquals(HttpStatusCode.Created, response.status)
            assertEquals(size.toLong(), repository.listAttachmentsForItem("big").single().sizeBytes)
        }
}
