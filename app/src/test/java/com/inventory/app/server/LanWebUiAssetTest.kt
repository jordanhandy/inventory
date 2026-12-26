package com.inventory.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.SearchField
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LanWebUiAssetTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private lateinit var blobStore: LocalMediaBlobStore
    private lateinit var importCoordinator: HomeboxImportCoordinator
    private lateinit var pairingManager: PairingManager
    private lateinit var assetDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        repository = RoomInventoryRepository(db) { 1_000_000L }
        blobStore = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("media"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
            minFreeBytes = 0L,
        )
        importCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = object : ThumbnailGenerator {
                override suspend fun generate(
                    sourceFile: File,
                    thumbOutputFile: File,
                    kind: AttachmentKind,
                    mimeType: String,
                ): MediaMetadata = MediaMetadata()
            },
            tempDir = tempFolder.newFolder("import-staging"),
            clock = { 1_000_000L },
        )
        pairingManager = PairingManager(repository = repository, clock = { 1_000_000L })
        assetDir = resolveLanUiAssetDir()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun resolveLanUiAssetDir(): File {
        val candidates = listOf(
            File("src/main/assets/lan-ui"),
            File("app/src/main/assets/lan-ui"),
        )
        return candidates.firstOrNull { it.isDirectory } ?: candidates.first()
    }

    private fun diskLanUiAssetProvider(): LanUiAssetProvider = LanUiAssetProvider { rawPath ->
        val segments = rawPath.split('/')
        if (!isSafeAssetPath(segments)) return@LanUiAssetProvider null
        val target = File(assetDir, rawPath).canonicalFile
        val root = assetDir.canonicalFile
        if (!target.path.startsWith(root.path + File.separator) || !target.isFile) {
            return@LanUiAssetProvider null
        }
        val contentType = when (target.extension.lowercase()) {
            "html" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "js", "mjs" -> "application/javascript; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "ico" -> "image/x-icon"
            "woff2" -> "font/woff2"
            else -> "application/octet-stream"
        }
        LanUiAsset(bytes = target.readBytes(), contentType = contentType)
    }

    @Test
    fun `the web pages offer the same search fields as the app`() {
        val pages = listOf(File(assetDir, "app.js"), File(assetDir, "../../../../../web-mirror/public/app.js")).map { it.readText() }
        for (page in pages) {
            for (field in SearchField.entries) {
                val entry = "['${field.key}', '${field.label}', ${field in SearchField.STANDARD}]"
                assertTrue("missing $entry", entry in page)
            }
        }
    }

    private fun testServer(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                inventoryServerModule(
                    repository = repository,
                    blobStore = blobStore,
                    importCoordinator = importCoordinator,
                    pairingManager = pairingManager,
                    lanUiAssetProvider = diskLanUiAssetProvider(),
                    clock = { 1_000_000L },
                )
            }
            block()
        }

    @Test
    fun `root returns offline HTML containing all required views with zero external URLs`() =
        testServer {
            val response = client.get("/")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("text/html; charset=utf-8", response.headers[HttpHeaders.ContentType])

            val html = response.bodyAsText()
            assertTrue("Expected <!doctype html>", html.contains("<!doctype html>", ignoreCase = true))
            assertFalse("HTML must not contain http:// URLs", html.contains("http://", ignoreCase = true))
            assertFalse("HTML must not contain https:// URLs", html.contains("https://", ignoreCase = true))
            assertFalse("HTML must not contain protocol-relative URLs", Regex("""(href|src)\s*=\s*["']//""").containsMatchIn(html))

            val lower = html.lowercase()
            assertTrue("Missing pairing view", lower.contains("pairing") || lower.contains("view-pair"))
            assertTrue("Missing items view", lower.contains("view-items"))
            assertTrue("Missing locations view", lower.contains("view-locations"))
            assertTrue("Missing labels view", lower.contains("view-labels"))
            assertTrue("Missing import view", lower.contains("view-import"))
            assertTrue("Missing sessions view", lower.contains("view-sessions"))
            assertTrue("Missing passphrase check", lower.contains("backup-export-pass-repeat"))
            assertTrue("Missing backups view", lower.contains("view-backups"))
            assertTrue("Missing web sync panel", lower.contains("sync-now-btn"))
            assertTrue("Missing Ask AI view", lower.contains("view-ask"))
            assertTrue("Missing optional item fields", lower.contains("""<details id="item-more""""))
            assertTrue("Missing save and add another", lower.contains("item-save-another-btn"))
            assertTrue("Missing theme choice", lower.contains("""<select id="theme-select""""))
            assertTrue("Missing stylesheet link", html.contains("/styles.css"))
            assertTrue("Missing SVG favicon link", html.contains("/favicon.svg"))
            assertTrue("Missing ICO favicon link", html.contains("/favicon.ico"))
            assertTrue("Missing api.js script", html.contains("/api.js"))
            assertTrue("Missing app.js script", html.contains("/app.js"))
        }

    @Test
    fun `pages carry the Catalogic name`() =
        testServer {
            val html = client.get("/").bodyAsText()
            assertTrue(html.contains("<title>Catalogic — LAN Workspace</title>"))
            assertTrue(html.contains("""<span class="brand-name">Catalogic</span>"""))
            assertTrue(html.contains("<h1>Catalogic LAN</h1>"))
            val script = client.get("/app.js").bodyAsText()
            assertFalse("Old name in a page title", script.contains("— Inventory LAN'"))
            assertTrue(client.get("/favicon.svg").bodyAsText().contains("Catalogic"))
        }

    @Test
    fun `favicon assets return 200 with exact Content-Type`() =
        testServer {
            val svg = client.get("/favicon.svg")
            assertEquals(HttpStatusCode.OK, svg.status)
            assertEquals("image/svg+xml", svg.headers[HttpHeaders.ContentType])
            assertTrue(svg.bodyAsText().contains("<svg"))

            val ico = client.get("/favicon.ico")
            assertEquals(HttpStatusCode.OK, ico.status)
            assertEquals("image/x-icon", ico.headers[HttpHeaders.ContentType])
        }

    @Test
    fun `static CSS and JS assets return 200 with exact Content-Type and no external URLs`() =
        testServer {
            val expected = listOf(
                "/styles.css" to "text/css; charset=utf-8",
                "/api.js" to "application/javascript; charset=utf-8",
                "/app.js" to "application/javascript; charset=utf-8",
            )
            for ((path, expectedType) in expected) {
                val response = client.get(path)
                assertEquals("Expected 200 for $path", HttpStatusCode.OK, response.status)
                assertEquals("Unexpected Content-Type for $path", expectedType, response.headers[HttpHeaders.ContentType])
                val body = response.bodyAsText()
                assertTrue("Expected non-empty body for $path", body.isNotBlank())
                assertFalse("$path must not contain http:// URLs", body.contains("http://", ignoreCase = true))
                assertFalse("$path must not contain https:// URLs", body.contains("https://", ignoreCase = true))
            }
        }

    @Test
    fun `path traversal attempts are rejected`() =
        testServer {
            val paths = listOf(
                "/../build.gradle.kts",
                "/..%2F..%2Fetc/passwd",
                "/%2e%2e/AndroidManifest.xml",
            )
            for (path in paths) {
                val response = client.get(path)
                assertTrue(
                    "Expected 400 or 404 for $path, got ${response.status}",
                    response.status == HttpStatusCode.BadRequest || response.status == HttpStatusCode.NotFound,
                )
            }
        }

    @Test
    fun `app js matches backend AttachmentKind enum and never checks IMAGE or PDF kinds`() =
        testServer {
            val js = client.get("/app.js").bodyAsText()
            for (kind in AttachmentKind.entries) {
                assertTrue(
                    "app.js must reference backend AttachmentKind '${kind.name}'",
                    js.contains("'${kind.name}'"),
                )
            }
            assertFalse(
                "app.js must not compare attachment kind against 'IMAGE'",
                Regex("""kind\s*===?\s*['"]IMAGE['"]""").containsMatchIn(js),
            )
            assertFalse(
                "app.js must not compare attachment kind against 'PDF'",
                Regex("""kind\s*===?\s*['"]PDF['"]""").containsMatchIn(js),
            )
        }

    @Test
    fun `home links open the item editor`() =
        testServer {
            val js = client.get("/app.js").bodyAsText()
            assertFalse("openItemModal does not exist", js.contains("openItemModal("))
            assertTrue(js.contains("btn.addEventListener('click', () => openItemDrawer(item.id))"))
            assertTrue(js.contains("$('home-add-item-btn')?.addEventListener('click', () => openItemDrawer(null))"))
        }

    @Test
    fun `getStats accepts skipAuthRedirect and bootstrap suppresses unauthenticated 401 alert`() =
        testServer {
            val apiJs = client.get("/api.js").bodyAsText()
            val appJs = client.get("/app.js").bodyAsText()
            assertTrue(
                "api.js getStats must accept and forward skipAuthRedirect",
                Regex("""getStats\s*\(\s*\{\s*skipAuthRedirect\s*=\s*false\s*\}\s*=\s*\{\s*\}\s*\)\s*\{\s*return request\('/stats',\s*\{\s*skipAuthRedirect\s*\}\);""").containsMatchIn(apiJs),
            )
            assertTrue(
                "app.js bootstrap must call api.getStats({ skipAuthRedirect: true })",
                appJs.contains("api.getStats({ skipAuthRedirect: true })"),
            )
        }
}
