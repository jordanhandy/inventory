package com.inventory.app.ai

import com.inventory.app.ai.AiException.Reason
import com.inventory.app.backup.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** Uses the user's own key. Nothing here is logged, because a request holds the prompt and the key. */
class OpenRouterProvider(
    private val secrets: SecretStore,
    private val model: suspend () -> String,
    private val url: String = "https://openrouter.ai/api/v1/chat/completions",
    private val timeoutMs: Int = 60_000,
) : CloudProvider {
    override val id = "openrouter"
    override val displayName = "OpenRouter"
    override val privacy = "Cloud, private values hidden"
    override val maxPromptTokens = 8_000

    override suspend fun availability(): Availability =
        if (key() == null) Availability.Unavailable("No API key is saved") else Availability.Ready

    private suspend fun key() = withContext(Dispatchers.IO) { secrets.get(OPENROUTER_KEY) }

    override fun generate(prompt: RedactedPrompt): Flow<String> = channelFlow {
        val key = key() ?: throw AiException(Reason.BAD_KEY, "No OpenRouter API key is saved")
        val connection = URL(url).openConnection() as HttpURLConnection
        // A blocked read ignores cancellation, so closing the socket is what stops it.
        val closer = launch { try { awaitCancellation() } finally { connection.disconnect() } }
        try {
            request(connection, key, body(model(), prompt))
        } catch (e: IOException) {
            ensureActive()
            throw when (e) {
                is SocketTimeoutException -> AiException(Reason.TIMEOUT, "OpenRouter took too long to answer")
                else -> AiException(Reason.OFFLINE, "Could not reach OpenRouter. Check the internet connection.")
            }
        } finally {
            closer.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun ProducerScope<String>.request(connection: HttpURLConnection, key: String, body: JsonObject) {
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $key")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
        if (connection.responseCode != 200) throw failure(connection.responseCode)

        connection.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data:")) continue // Comments keep the connection alive.
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") return
                val event = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                (event["error"] as? JsonObject)?.let { throw failure(it["code"]?.jsonPrimitive?.intOrNull ?: 0) }
                val choice = event["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                val text = (choice?.get("delta") as? JsonObject)?.get("content")?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrEmpty()) send(text)
            }
        }
        throw AiException(Reason.FAILED, "The answer from OpenRouter was cut off. Try again.")
    }

    private fun body(model: String, prompt: RedactedPrompt) = buildJsonObject {
        put("model", model)
        put("stream", true)
        put("max_tokens", 2_000)
        putJsonObject("provider") {
            put("data_collection", "deny")
            put("zdr", true)
        }
        putJsonArray("messages") {
            add(message("system", prompt.system))
            add(message("user", prompt.user))
        }
    }

    private fun message(role: String, content: String) = buildJsonObject { put("role", role); put("content", content) }

    /** Built from the status alone. The server's own text could repeat parts of the request. */
    private fun failure(status: Int) = when (status) {
        400 -> AiException(Reason.FAILED, "OpenRouter refused the request. Check the model name in AI settings.")
        401 -> AiException(Reason.BAD_KEY, "OpenRouter rejected the API key. Check it in AI settings.")
        402 -> AiException(Reason.NO_CREDIT, "The OpenRouter account has no credit left")
        404, 503 -> AiException(Reason.NO_PRIVATE_PROVIDER, "No provider that keeps no data offers this model right now. Choose another model.")
        408, 504 -> AiException(Reason.TIMEOUT, "OpenRouter took too long to answer")
        429 -> AiException(Reason.RATE_LIMITED, "OpenRouter is limiting requests. Wait a moment and try again.")
        else -> AiException(Reason.FAILED, "OpenRouter could not answer (error $status). Try again.")
    }
}
