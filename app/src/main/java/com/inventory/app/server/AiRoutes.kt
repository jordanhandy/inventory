package com.inventory.app.server

import com.inventory.app.ai.AiException
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiTurn
import com.inventory.app.ai.Availability
import com.inventory.app.ai.OnDeviceProvider
import com.inventory.app.ai.PreparedQuery
import com.inventory.app.ai.SentTurn
import com.inventory.app.ai.numberedCitations
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.flow.last
import kotlinx.serialization.Serializable
import java.util.UUID

private const val PREVIEW_LIFETIME_MS = 10 * 60_000L
private const val MAX_PREVIEWS = 20

@Serializable
data class AiProviderDto(
    val id: String, val name: String, val onDevice: Boolean, val privacy: String,
    val available: Boolean, val reason: String?, val selected: Boolean,
)

@Serializable
data class AiProvidersResponse(val providers: List<AiProviderDto>)

@Serializable
data class AiTurnDto(val question: String, val answer: String, val sent: SentTurn? = null)

/** Either a [question], or the [confirmToken] of a preview that may now be sent. */
@Serializable
data class AiQueryRequest(val question: String = "", val history: List<AiTurnDto> = emptyList(), val confirmToken: String? = null)

@Serializable
data class AiCitationDto(val ref: Int, val itemId: String, val name: String, val locationId: String?, val location: String?)

@Serializable
data class AiQueryResponse(
    val provider: String,
    val onDevice: Boolean,
    val redactions: Map<String, Int>,
    val answer: String? = null,
    val citations: List<AiCitationDto>? = null,
    /** Return it in the history of later questions. */
    val sent: SentTurn? = null,
    val preview: String? = null,
    val confirmToken: String? = null,
)

internal class ExpiredPreviewException : Exception("This preview has expired. Ask again.")

/** 401 is left out on purpose: the browser would take it for a lost session and sign out. */
internal fun AiException.httpStatus(): HttpStatusCode = when (reason) {
    AiException.Reason.RATE_LIMITED -> HttpStatusCode.TooManyRequests
    AiException.Reason.TIMEOUT -> HttpStatusCode.GatewayTimeout
    AiException.Reason.TOO_LARGE -> HttpStatusCode.UnprocessableEntity
    AiException.Reason.UNAVAILABLE, AiException.Reason.OFFLINE, AiException.Reason.BUSY, AiException.Reason.LOW_MEMORY ->
        HttpStatusCode.ServiceUnavailable
    else -> HttpStatusCode.BadGateway
}

/** Prompts that wait for approval. Each token works once, for the session that received it. */
private class Previews(private val clock: () -> Long) {
    private class Entry(val query: PreparedQuery, val sessionId: String, val expiresAt: Long)

    private val entries = linkedMapOf<String, Entry>()

    @Synchronized
    fun add(query: PreparedQuery, sessionId: String): String {
        entries.values.removeAll { it.expiresAt < clock() }
        while (entries.size >= MAX_PREVIEWS) entries.remove(entries.keys.first())
        return UUID.randomUUID().toString().also { entries[it] = Entry(query, sessionId, clock() + PREVIEW_LIFETIME_MS) }
    }

    @Synchronized
    fun take(token: String, sessionId: String): PreparedQuery {
        val entry = entries[token]?.takeIf { it.sessionId == sessionId } ?: throw ExpiredPreviewException()
        entries.remove(token)
        return if (entry.expiresAt < clock()) throw ExpiredPreviewException() else entry.query
    }
}

internal fun Route.aiRoutes(engine: AiQueryEngine, clock: () -> Long, sessionId: (ApplicationCall) -> String) {
    val previews = Previews(clock)
    route("/ai") {
        get("/providers") {
            call.respond(
                AiProvidersResponse(
                    engine.status().map { (provider, availability, selected) ->
                        val reason = when (availability) {
                            Availability.Ready -> null
                            Availability.Downloadable -> "Download it in the app first"
                            is Availability.Unavailable -> availability.reason
                        }
                        AiProviderDto(
                            provider.id, provider.displayName, provider is OnDeviceProvider, provider.privacy, reason == null, reason, selected,
                        )
                    },
                ),
            )
        }

        post("/query") {
            val request = call.receive<AiQueryRequest>()
            val query = request.confirmToken?.let { previews.take(it, sessionId(call)) }
                ?: engine.prepare(request.question, request.history.map { AiTurn(it.question, it.answer, it.sent) })
            val base = AiQueryResponse(query.provider.displayName, query.provider is OnDeviceProvider, query.prompt.redactions)
            if (request.confirmToken == null && query.needsConfirmation) {
                call.respond(base.copy(preview = query.prompt.fullText, confirmToken = previews.add(query, sessionId(call))))
                return@post
            }
            val answer = engine.run(query).last()
            call.respond(
                base.copy(
                    answer = answer.text,
                    sent = answer.sent,
                    citations = numberedCitations(answer.citations, query.prompt).map { (ref, context) ->
                        val item = context.detail.item
                        AiCitationDto(ref, item.id, item.name, item.locationId, context.path.lastOrNull())
                    },
                ),
            )
        }
    }
}
