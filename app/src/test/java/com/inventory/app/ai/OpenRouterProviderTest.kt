package com.inventory.app.ai

import com.inventory.app.backup.FakeSecretStore
import com.inventory.app.model.Item
import com.inventory.app.ui.FakeInventoryRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.time.LocalDate

class OpenRouterProviderTest {
    private val secrets = FakeSecretStore().apply { put(OPENROUTER_KEY, "sk-or-SECRETKEY") }
    private val prompt = runBlocking {
        val repo = FakeInventoryRepository()
        repo.upsertItem(Item(id = "d", name = "Drill \"X\"", serialNumber = "SN-1234", createdAt = 1, updatedAt = 1))
        RedactedPrompt.build(InventoryRetriever(repo).retrieve("drill"), "drill", emptyList(), LocalDate.now(), 8000, emptySet())
    }

    private fun chunk(text: String) = """data: {"choices":[{"index":0,"delta":{"content":"$text"}}]}""" + "\n\n"

    private fun withServer(handler: suspend ApplicationCall.() -> Unit, block: suspend (OpenRouterProvider) -> Unit) = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing { post("/chat") { call.handler() } }
        }.start(wait = false)
        try {
            block(provider(server.engine.resolvedConnectors().first().port))
        } finally {
            server.stop(0, 200)
        }
    }

    private fun provider(port: Int) =
        OpenRouterProvider(secrets, { "vendor/model" }, "http://127.0.0.1:$port/chat", timeoutMs = 700)

    private suspend fun failure(provider: OpenRouterProvider): AiException =
        runCatching { provider.generate(prompt).toList() }.exceptionOrNull() as AiException

    @Test fun `sends the redacted prompt, the key and the privacy rules, and streams the answer`() {
        var auth: String? = null
        var body = ""
        withServer({
            auth = request.header(HttpHeaders.Authorization)
            body = receiveText()
            respondTextWriter(ContentType.Text.EventStream) {
                write(": OPENROUTER PROCESSING\n\n"); write(chunk("Hel")); flush(); write(chunk("lo é"))
                write("""data: {"choices":[{"delta":{"content":""},"finish_reason":"stop"}],"usage":{"total_tokens":9}}""" + "\n\n")
                write("data: [DONE]\n\n")
            }
        }) { provider ->
            assertEquals("Hello é", provider.generate(prompt).toList().joinToString(""))
        }
        assertEquals("Bearer sk-or-SECRETKEY", auth)
        val json = Json.parseToJsonElement(body).jsonObject
        assertEquals("vendor/model", json.getValue("model").jsonPrimitive.content)
        assertTrue(json.getValue("stream").jsonPrimitive.boolean)
        val routing = json.getValue("provider").jsonObject
        assertEquals("deny", routing.getValue("data_collection").jsonPrimitive.content)
        assertTrue(routing.getValue("zdr").jsonPrimitive.boolean)
        val messages = json.getValue("messages").jsonArray.map { it.jsonObject.getValue("content").jsonPrimitive.content }
        assertEquals(listOf(prompt.system, prompt.user), messages)
        assertFalse(body.contains("SN-1234"))
    }

    @Test fun `http errors become clear reasons that never repeat the key`() {
        val expected = mapOf(
            401 to AiException.Reason.BAD_KEY, 402 to AiException.Reason.NO_CREDIT, 403 to AiException.Reason.FAILED,
            404 to AiException.Reason.NO_PRIVATE_PROVIDER, 408 to AiException.Reason.TIMEOUT, 429 to AiException.Reason.RATE_LIMITED,
            500 to AiException.Reason.FAILED, 503 to AiException.Reason.NO_PRIVATE_PROVIDER,
        )
        for ((status, reason) in expected) {
            withServer({
                respondText("""{"error":{"code":$status,"message":"bad sk-or-SECRETKEY"}}""", ContentType.Application.Json, HttpStatusCode.fromValue(status))
            }) { provider ->
                val e = failure(provider)
                assertEquals("$status", reason, e.reason)
                assertFalse(e.message!!.contains("SECRETKEY"))
            }
        }
    }

    @Test fun `an error inside the stream is not taken for a full answer`() = withServer({
        respondTextWriter(ContentType.Text.EventStream) {
            write(chunk("Half"))
            write("""data: {"error":{"code":429,"message":"slow down"},"choices":[{"delta":{"content":""},"finish_reason":"error"}]}""" + "\n\n")
        }
    }) { assertEquals(AiException.Reason.RATE_LIMITED, failure(it).reason) }

    @Test fun `a stream that stops early is an error`() = withServer({
        respondTextWriter(ContentType.Text.EventStream) { write(chunk("Half")) }
    }) { assertEquals(AiException.Reason.FAILED, failure(it).reason) }

    @Test fun `silence is a timeout`() = withServer({
        delay(3_000); respondText("late")
    }) { assertEquals(AiException.Reason.TIMEOUT, failure(it).reason) }

    @Test fun `no connection is reported as offline`() = runBlocking {
        val closed = ServerSocket(0).use { it.localPort }
        assertEquals(AiException.Reason.OFFLINE, failure(provider(closed)).reason)
    }

    @Test fun `a redirect is refused, so the prompt goes nowhere else`() {
        var calls = 0
        withServer({ calls++; response.header(HttpHeaders.Location, "/chat"); respondText("", status = HttpStatusCode.TemporaryRedirect) }) {
            assertEquals(AiException.Reason.FAILED, failure(it).reason)
        }
        assertEquals(1, calls)
    }

    @Test fun `cancelling closes the connection at once`() {
        val closed = CompletableDeferred<Unit>()
        withServer({
            respondTextWriter(ContentType.Text.EventStream) {
                try {
                    while (true) { write(chunk("x")); flush(); delay(20) }
                } finally {
                    closed.complete(Unit)
                }
            }
        }) { provider ->
            val started = CompletableDeferred<Unit>()
            val job = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { provider.generate(prompt).collect { started.complete(Unit) } }
            withTimeout(5_000) { started.await(); job.cancelAndJoin(); closed.await() }
        }
    }

    @Test fun `without a key it is unavailable`() {
        secrets.put(OPENROUTER_KEY, null)
        runBlocking {
            assertTrue(provider(1).availability() is Availability.Unavailable)
            assertEquals(AiException.Reason.BAD_KEY, failure(provider(1)).reason)
        }
    }
}
