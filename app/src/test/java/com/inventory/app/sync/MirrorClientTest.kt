package com.inventory.app.sync

import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.sync.SyncException.Reason
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class MirrorClientTest {
    @get:Rule val temp = TemporaryFolder()
    private val token = "SECRET-TOKEN-0123456789-0123456789"
    private class Seen(val method: String, val path: String, val auth: String?, val body: ByteArray)
    private val seen = CopyOnWriteArrayList<Seen>()
    private val healthy = """{"protocol":1,"inventoryId":"inv","version":7,"items":1,"attachments":0,"blobs":0,"lastSyncedAt":5,"later":true}"""

    private suspend fun ApplicationCall.answerHello(key: String = token) =
        respondText("""{"protocol":1,"proof":"${mirrorProof(key, request.queryParameters["nonce"]!!)}"}""")

    private fun withServer(hello: suspend ApplicationCall.() -> Unit = { answerHello() }, handler: suspend ApplicationCall.() -> Unit, block: suspend (MirrorClient) -> Unit) =
        runBlocking {
            val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                routing {
                    route("{...}") {
                        handle {
                            seen += Seen(call.request.httpMethod.value, call.request.path(), call.request.header(HttpHeaders.Authorization), call.receive())
                            if (call.request.path().endsWith("/sync/v1/hello")) call.hello() else call.handler()
                        }
                    }
                }
            }.start(wait = false)
            try {
                block(client(server.engine.resolvedConnectors().first().port))
            } finally {
                server.stop(0, 200)
            }
        }

    private fun client(port: Int, path: String = "") = MirrorClient(parseMirrorUrl("http://127.0.0.1:$port$path"), token, timeoutMs = 700)

    private suspend fun failure(block: suspend () -> Unit): SyncException {
        val e = runCatching { block() }.exceptionOrNull()
        assertTrue("$e", e is SyncException)
        assertFalse(e!!.message!!, e.message!!.contains("SECRET"))
        return e as SyncException
    }

    @Test fun `the server is checked once before the token is sent`() = withServer(handler = { respondText(healthy) }) { client ->
        assertEquals(MirrorHealth("inv", 7, 1, 0, 0, 5), client.health())
        client.health()
        assertEquals(listOf("/sync/v1/hello", "/sync/v1/health", "/sync/v1/health"), seen.map { it.path })
        assertEquals(listOf(null, "Bearer $token", "Bearer $token"), seen.map { it.auth })
    }

    @Test fun `a server without the token gets neither token nor data`() {
        val delta = MirrorDelta(inventoryId = "inv", baseVersion = 0, version = 1)
        for (answer in listOf<suspend ApplicationCall.() -> Unit>(
            { answerHello("another key") }, { respondText("<html>router</html>") }, { respondText("""{"protocol":1}""") }, { respond(HttpStatusCode.NotFound) },
        )) {
            seen.clear()
            withServer(answer, { respondText(healthy) }) { client ->
                assertEquals(Reason.WRONG_SERVER, failure { client.sendDelta(delta) }.reason)
                assertEquals(Reason.WRONG_SERVER, failure { client.health() }.reason)
            }
            assertTrue(seen.all { it.path.endsWith("hello") && it.auth == null && it.body.isEmpty() })
        }
    }

    @Test fun `another protocol version is refused`() = withServer({
        respondText("""{"protocol":2,"proof":"${mirrorProof(token, request.queryParameters["nonce"]!!)}"}""")
    }, { respondText(healthy) }) { assertEquals(Reason.WRONG_SERVER, failure { it.health() }.reason) }

    @Test fun `deltas and files are sent whole`() {
        val file = temp.newFile().apply { writeBytes(ByteArray(300_000) { it.toByte() }) }
        withServer(handler = { if (request.httpMethod.value == "PUT") respond(HttpStatusCode.NoContent) else respondText("""{"missingBlobHashes":["aa"]}""") }) { client ->
            assertEquals(listOf("aa"), client.sendDelta(MirrorDelta(inventoryId = "é", baseVersion = 0, version = 1)))
            client.upload("ff", file)
            assertEquals("é", MIRROR_JSON.decodeFromString(MirrorDelta.serializer(), seen[1].body.decodeToString()).inventoryId)
            assertEquals("PUT /sync/v1/blobs/ff", "${seen[2].method} ${seen[2].path}")
            assertArrayEquals(file.readBytes(), seen[2].body)
        }
    }

    @Test fun `files and rows can be fetched back`() = withServer(handler = {
        if (request.path().endsWith("/export")) respondText("""{"protocol":1,"inventoryId":"inv","version":3,"locations":[],"labels":[],"items":[],"attachments":[]}""")
        else if (request.path().endsWith("/blobs/aa")) respondBytes(ByteArray(5) { 1 }) else respond(HttpStatusCode.NotFound)
    }) { client ->
        assertEquals(3, client.export().version)
        assertEquals(5, client.download("aa") { it.readBytes().size })
        assertNull(client.download("bb") { it.readBytes().size })
    }

    @Test fun `a full phone is not reported as a network problem`() = withServer(handler = { respondBytes(ByteArray(5)) }) { client ->
        val e = runCatching { client.download("aa") { throw InsufficientStorageException("full") } }.exceptionOrNull()
        assertTrue("$e", e is InsufficientStorageException)
    }

    @Test fun `a mirror below a path works`() = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing { route("/inventory/sync/v1/{call}") { handle { if (call.parameters["call"] == "hello") call.answerHello() else call.respondText(healthy) } } }
        }.start(wait = false)
        try {
            assertEquals(7, client(server.engine.resolvedConnectors().first().port, "/inventory/").health().version)
        } finally {
            server.stop(0, 200)
        }
    }

    @Test fun `each failure has its own reason`() {
        for ((status, reason) in mapOf(
            401 to Reason.BAD_TOKEN, 409 to Reason.CONFLICT, 413 to Reason.TOO_LARGE, 507 to Reason.LOW_STORAGE, 500 to Reason.FAILED, 502 to Reason.FAILED, 400 to Reason.FAILED,
        )) withServer(handler = { respondText("SECRET server text", status = HttpStatusCode.fromValue(status)) }) {
            assertEquals("$status", reason, failure { it.health() }.reason)
        }
        withServer(handler = { respondText("not json") }) { assertEquals(Reason.FAILED, failure { it.health() }.reason) }
    }

    @Test fun `redirects are not followed`() {
        for (onHello in listOf(true, false)) {
            seen.clear()
            val redirect: suspend ApplicationCall.() -> Unit = { response.header(HttpHeaders.Location, "/elsewhere"); respond(HttpStatusCode.Found) }
            withServer(if (onHello) redirect else ({ answerHello() }), redirect) { assertEquals(Reason.BAD_ADDRESS, failure { it.health() }.reason) }
            assertTrue(seen.none { it.path == "/elsewhere" })
        }
    }

    @Test fun `no answer is a network problem`() {
        withServer(handler = { delay(3_000) }) { assertEquals(Reason.OFFLINE, failure { it.health() }.reason) }
        val closed = ServerSocket(0).use { it.localPort }
        runBlocking { assertEquals(Reason.OFFLINE, failure { client(closed).health() }.reason) }
    }

    @Test fun `cancelling stops a running request at once`() {
        val started = CompletableDeferred<Unit>()
        withServer(handler = { started.complete(Unit); delay(5_000) }) { client ->
            coroutineScope {
                val job = launch(Dispatchers.IO) { client.health() }
                withTimeout(2_000) { started.await() }
                withTimeout(500) { job.cancelAndJoin() }
            }
        }
    }

    @Test fun `plain HTTP to a public address never connects`() = runBlocking {
        assertEquals(Reason.BAD_ADDRESS, failure { MirrorClient(parseMirrorUrl("http://8.8.8.8"), token).health() }.reason)
    }
}
