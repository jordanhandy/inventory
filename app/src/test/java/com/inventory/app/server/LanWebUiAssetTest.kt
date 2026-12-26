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
import io.ktor.client.statement.bodyAsBytes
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
            assertTrue("Missing search on Home", html.contains("""<form id="home-search-form""""))
            assertTrue("Import and export share one entry", Regex("""data-view="import"[^>]*>\s*(?:<svg[^>]*>.*?</svg>\s*)?<span>Import/Export</span>\s*<""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(html))
            val navSection = Regex("""<nav id="primary-nav"[^>]*>(.*?)</nav>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1).orEmpty()
            val navButtons = Regex("""<button[^>]*class="nav-tab[^"]*"[^>]*>(.*?)</button>""", RegexOption.DOT_MATCHES_ALL).findAll(navSection).toList()
            assertEquals("Expected 8 primary nav tabs", 8, navButtons.size)
            for (btn in navButtons) {
                assertTrue("Primary nav tab missing icon: ${btn.value}", btn.groupValues[1].contains("""<svg class="icon"""") && btn.groupValues[1].contains("""aria-hidden="true""""))
            }
            assertTrue("Missing item preview panel", html.contains("""id="item-panel""""))
            assertFalse("Location sidebar must be replaced by a menu", html.contains("""id="location-sidebar""""))
            assertTrue("Missing items sort control", html.contains("""id="items-sort""""))
            assertTrue("Missing items group control", html.contains("""id="items-group""""))
            assertTrue("Missing bulk edit button", html.contains("""id="bulk-edit-btn""""))
            assertTrue("Missing bulk asset IDs button", html.contains("""id="bulk-asset-id-btn""""))
            assertTrue("Missing ensure asset IDs action", html.contains("""id="action-ensure-asset-ids-btn""""))
            assertTrue("Missing set primary photos action", html.contains("""id="action-set-primary-photos-btn""""))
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

    @Test
    fun `fonts are served from the app with their licences`() =
        testServer {
            val css = client.get("/styles.css").bodyAsText()
            val urls = Regex("""url\(([^)]*)\)""").findAll(css).map { it.groupValues[1].trim('"', '\'') }.toList()
            assertEquals("Bricolage 600, 700; Plex Sans 400, 500, 600; Plex Mono 600", 6, urls.size)
            for (url in urls) {
                assertTrue("$url is outside /fonts/", url.startsWith("/fonts/"))
                val font = client.get(url)
                assertEquals(url, HttpStatusCode.OK, font.status)
                assertEquals(url, "font/woff2", font.headers[HttpHeaders.ContentType])
                assertEquals(url, "wOF2", font.bodyAsBytes().take(4).toByteArray().decodeToString())
            }
            for (name in listOf("OFL-Bricolage.txt", "OFL-Plex.txt")) {
                assertTrue(name, "SIL OPEN FONT LICENSE" in File(assetDir, "fonts/$name").readText().uppercase())
            }
        }

    @Test
    fun `text colours reach the contrast minimum in both modes`() {
        val css = File(assetDir, "styles.css").readText()
        val text = listOf("bg", "surface", "surface-2", "surface-hover").flatMap { listOf("text" to it, "text-muted" to it) } +
            listOf("bg", "surface", "surface-2").flatMap { listOf("accent" to it, "danger" to it) } +
            listOf(
                "accent-text" to "accent",
                "accent-text" to "accent-hover",
                "accent-soft-text" to "accent-soft",
                "text-muted" to "accent-soft",
                "tag-text" to "tag",
                "ink-text" to "ink",
                "nav-text" to "nav",
                "panel-blue-text" to "panel-blue",
                "danger-text" to "danger",
                "danger-text" to "danger-hover",
                "danger-soft-text" to "danger-soft",
                "warn" to "warn-soft",
                "success" to "success-soft",
            )
        for (mode in listOf("light", "dark")) {
            fun luminance(token: String): Double {
                val value = Regex("""--$token-$mode:\s*#([0-9a-fA-F]{6});""").find(css)?.groupValues?.get(1)
                    ?: throw AssertionError("--$token-$mode is missing")
                val (r, g, b) = value.chunked(2).map {
                    val c = it.toInt(16) / 255.0
                    if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
                }
                return 0.2126 * r + 0.7152 * g + 0.0722 * b
            }
            fun check(pairs: List<Pair<String, String>>, minimum: Double) {
                for ((front, back) in pairs) {
                    val (dark, light) = listOf(luminance(front) + 0.05, luminance(back) + 0.05).sorted()
                    assertTrue("$mode $front on $back is only ${light / dark}:1", light / dark >= minimum)
                }
            }
            check(text, 4.5)
            check(listOf("border-strong" to "bg", "border-strong" to "surface"), 3.0)
        }
    }
}
