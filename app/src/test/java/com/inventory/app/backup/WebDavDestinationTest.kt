package com.inventory.app.backup

import androidx.test.core.app.ApplicationProvider
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class WebDavDestinationTest {
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val authorization = "Basic dXPDqXI6cMOkc3M=" // usér:päss
    private var forced: HttpStatusCode? = null
    private var canMove = true
    private var lengths = mutableListOf<String?>()
    private var moved: String? = null
    private lateinit var temp: File
    private lateinit var base: String

    private val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
        routing { route("{path...}") { handle { answer(call) } } }
    }

    private suspend fun answer(call: ApplicationCall) {
        forced?.let { call.response.header(HttpHeaders.Location, "http://127.0.0.1:1/"); return call.respond(it) }
        if (call.request.header(HttpHeaders.Authorization) != authorization) return call.respond(HttpStatusCode.Unauthorized)
        val path = call.request.path().split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() }
        if (path.firstOrNull() != "my backups") return call.respond(HttpStatusCode.NotFound)
        val name = path.getOrNull(1)
        when (call.request.httpMethod.value) {
            "PROPFIND" -> {
                check(call.request.header("Depth") == "1")
                val entries = files.keys.joinToString("") {
                    "<x:response><x:href>/my%20backups/${it.encodeURLPathPart()}</x:href><x:propstat><x:prop><x:resourcetype/></x:prop></x:propstat></x:response>"
                }
                val folder = { p: String -> "<x:response><x:href>$p</x:href><x:propstat><x:prop><x:resourcetype><x:collection/></x:resourcetype></x:prop></x:propstat></x:response>" }
                call.respondText(
                    "<?xml version=\"1.0\"?><x:multistatus xmlns:x=\"DAV:\">${folder("$base/")}${folder("/my%20backups/sub/")}$entries</x:multistatus>",
                    status = HttpStatusCode.MultiStatus,
                )
            }
            "PUT" -> {
                lengths += call.request.header(HttpHeaders.ContentLength)
                files[name!!] = call.receive<ByteArray>()
                call.respond(HttpStatusCode.Created)
            }
            "GET" -> files[name]?.let { call.respond(ByteArrayContent(it)) } ?: call.respond(HttpStatusCode.NotFound)
            "MOVE" -> {
                if (!canMove) return call.respond(HttpStatusCode.MethodNotAllowed)
                moved = call.request.header("Destination")
                files[moved!!.substringAfterLast('/').decodeURLPart()] = files.remove(name)!!
                call.respond(HttpStatusCode.Created)
            }
            "DELETE" -> call.respond(if (files.remove(name) != null) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
        }
    }

    @Before fun setUp() {
        server.start()
        base = "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}/my%20backups"
        temp = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "dav").apply { mkdirs() }
    }

    @After fun tearDown() = server.stop(0, 0)

    private fun open(address: String = base, password: String = "päss") = WebDavDestination(parseServerUrl(address), "usér", password, temp)

    private fun failure(address: String = base, password: String = "päss", block: suspend (BackupDestination) -> Unit = { it.list() }) =
        assertThrows(BackupServerException::class.java) { runBlocking { block(open(address, password)) } }

    @Test fun `files can be written, listed, read, renamed and deleted`() = runBlocking {
        val folder = open()
        val bytes = ByteArray(300_000) { it.toByte() }
        val file = folder.create("a b#1+ü.partial")
        folder.write(file) { it.write(bytes) }
        assertEquals("a server must know the size at the start", listOf<String?>("300000"), lengths)
        assertEquals(listOf("a b#1+ü.partial"), folder.list().map { it.name })
        assertArrayEquals(bytes, folder.input(folder.list().single()).use { it.readBytes() })
        val renamed = folder.rename(file, "a b.zip")!!
        assertEquals("$base/a%20b.zip", moved)
        assertEquals(listOf("a b.zip"), folder.list().map { it.name })
        folder.delete(renamed)
        folder.delete(renamed)
        assertTrue(folder.list().isEmpty())
        assertTrue(temp.list()!!.isEmpty())
    }

    @Test fun `a server that cannot rename reports it`() = runBlocking {
        canMove = false
        val file = open().create("a").also { open().write(it) { out -> out.write(1) } }
        assertNull(open().rename(file, "b"))
    }

    @Test fun `a backup that fails halfway is not sent`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { open().write(BackupFile("a", "a")) { it.write(1); error("stop") } }
        }
        assertTrue(files.isEmpty() && temp.list()!!.isEmpty())
    }

    @Test fun `the check leaves nothing behind`() = runBlocking {
        open().check()
        assertTrue(files.isEmpty())
        canMove = false
        open().check()
        assertTrue(files.isEmpty())
    }

    @Test fun `each problem has its own message, without password or address`() {
        val messages = buildList {
            add(failure(password = "wrong"))
            add(failure(address = base.replace("my%20backups", "gone")))
            for (code in listOf(302, 403, 413, 500, 507)) { forced = HttpStatusCode.fromValue(code); add(failure()) }
            add(failure(address = "http://127.0.0.1:1/x"))
        }
        assertEquals(messages.toString(), messages.size, messages.map { it.message }.toSet().size)
        assertFalse(messages.any { "127.0.0.1" in it.message!! || "wrong" in it.message!! })
        // Only problems that can go away by themselves are tried again.
        assertEquals(listOf(false, false, false, false, false, true, false, true), messages.map { shouldRetry(it, 0) })
        assertTrue(messages.all { backupErrorMessage(it) == it.message })
    }

    @Test fun `a connection cut during reading or writing is a connection problem, not a damaged backup`() {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val answers = thread {
            runCatching {
                while (true) socket.accept().use { s ->
                    val request = ByteArray(1024).let { String(it, 0, s.getInputStream().read(it)) }
                    if (request.startsWith("GET")) s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\nabc".toByteArray()); flush() }
                }
            }
        }
        val address = "http://127.0.0.1:${socket.localPort}/x"
        assertTrue(shouldRetry(failure(address) { it.input(BackupFile("a", "a")).use { s -> s.readBytes() } }, 0))
        assertTrue(shouldRetry(failure(address) { it.write(BackupFile("a", "a")) { out -> repeat(200) { out.write(ByteArray(65536)) } } }, 0))
        socket.close()
        answers.join(2000)
    }

    @Test fun `stopping a backup ends the upload at once`() {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val connected = CompletableDeferred<Unit>()
        val silent = thread { runCatching { val s = socket.accept(); connected.complete(Unit); Thread.sleep(20_000); s.close() } }
        runBlocking {
            val upload = launch(Dispatchers.IO) { open("http://127.0.0.1:${socket.localPort}/x").write(BackupFile("a", "a")) { it.write(1) } }
            connected.await()
            withTimeout(3000) { upload.cancelAndJoin() }
        }
        silent.interrupt()
        socket.close()
    }

    @Test fun `addresses are checked`() {
        assertEquals("https://nas.example/My%20Backups", parseServerUrl(" https://NAS.example/My Backups/ ").toString().removeSuffix("/"))
        for (bad in listOf("", "nas.example", "ftp://nas", "https://user:pw@nas/", "https://nas/?a=1", "https://nas/#a")) {
            assertThrows(bad, IllegalArgumentException::class.java) { parseServerUrl(bad) }
        }
    }

    @Test fun `plain HTTP outside a private network never sends the password`() {
        val e = failure(address = "http://93.184.215.14/x")
        assertTrue(e.message, e.message!!.contains("private network"))
        assertFalse(shouldRetry(e, 0))
    }
}
