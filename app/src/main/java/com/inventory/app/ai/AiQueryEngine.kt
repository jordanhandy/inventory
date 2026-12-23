package com.inventory.app.ai

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** A question with its final prompt. Running it sends exactly [prompt]. */
class PreparedQuery internal constructor(
    val question: String,
    val provider: AiModelProvider,
    val prompt: AiPrompt,
    val needsConfirmation: Boolean,
    internal val generate: () -> Flow<String>,
)

/** [text] is the whole answer so far. [sent] belongs in the [AiTurn] of a finished cloud answer. */
data class AiAnswer(
    val text: String,
    val citations: List<ItemContext> = emptyList(),
    val done: Boolean = false,
    val sent: SentTurn? = null,
)

data class ProviderStatus(val provider: AiModelProvider, val availability: Availability, val selected: Boolean)

/** The only way to ask a question, for both the app and the LAN API, so redaction cannot be skipped. */
class AiQueryEngine(
    private val retriever: InventoryRetriever,
    private val settings: AiSettingsStore,
    private val providers: List<AiModelProvider>,
    private val today: () -> LocalDate = LocalDate::now,
) {
    suspend fun status(): List<ProviderStatus> {
        val current = settings.settings()
        val all = providers.map { it to availability(it, current) }
        val selected = current.providerId ?: all.firstOrNull { it.first is OnDeviceProvider && it.second == Availability.Ready }?.first?.id
        return all.map { (provider, availability) -> ProviderStatus(provider, availability, provider.id == selected) }
    }

    /** Reads the whole inventory, so it leaves the main thread. */
    suspend fun prepare(question: String, history: List<AiTurn>): PreparedQuery = withContext(Dispatchers.Default) {
        val asked = question.trim()
        require(asked.isNotEmpty()) { "Enter a question" }
        require(asked.length <= MAX_QUESTION_CHARS) { "Use at most $MAX_QUESTION_CHARS characters" }

        val chosen = status().firstOrNull { it.selected } ?: throw AiException(
            AiException.Reason.UNAVAILABLE, "No on-device model is ready. Set one up under Tools, AI assistant.",
        )
        requireReady(chosen.provider, chosen.availability)

        val current = settings.settings()
        val retrieval = retriever.retrieve(asked, history.lastOrNull()?.question)
        when (val provider = chosen.provider) {
            is OnDeviceProvider -> {
                val prompt = PlainPrompt.build(retrieval, asked, history, today(), provider.maxPromptTokens)
                PreparedQuery(asked, provider, prompt, needsConfirmation = false) { provider.generate(prompt) }
            }
            is CloudProvider -> {
                val prompt = RedactedPrompt.build(retrieval, asked, history, today(), provider.maxPromptTokens, current.shareableFields)
                PreparedQuery(asked, provider, prompt, current.confirmBeforeSend) { provider.generate(prompt) }
            }
        }
    }

    fun run(query: PreparedQuery): Flow<AiAnswer> = flow {
        // Settings may have changed while the user read the preview.
        requireReady(query.provider, availability(query.provider, settings.settings()))
        val raw = StringBuilder()
        try {
            query.generate().collect { chunk ->
                raw.append(chunk)
                emit(AiAnswer(visible(raw.toString(), query.prompt, done = false)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiException) {
            throw e
        } catch (e: Exception) {
            // The type only: a message could hold part of the prompt.
            Log.w("AiQueryEngine", "${query.provider.id} failed: ${e.javaClass.name}")
            throw AiException(AiException.Reason.FAILED, "${query.provider.displayName} could not answer. Try again.")
        }
        val text = visible(raw.toString(), query.prompt, done = true).trim()
        if (text.isEmpty()) throw AiException(AiException.Reason.FAILED, "${query.provider.displayName} gave an empty answer. Try again.")
        emit(AiAnswer(text, citations(text, query.prompt), done = true, (query.prompt as? RedactedPrompt)?.sent(raw.toString())))
    }

    private suspend fun availability(provider: AiModelProvider, current: AiSettings): Availability =
        if (provider is CloudProvider && !current.cloudEnabled) Availability.Unavailable("Cloud AI is turned off") else provider.availability()

    private fun requireReady(provider: AiModelProvider, availability: Availability) {
        val reason = when (availability) {
            Availability.Ready -> return
            Availability.Downloadable -> "the model is not downloaded yet"
            is Availability.Unavailable -> availability.reason
        }
        throw AiException(AiException.Reason.UNAVAILABLE, "${provider.displayName} is not available: $reason")
    }
}
