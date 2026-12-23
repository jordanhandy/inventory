package com.inventory.app.ai

import kotlinx.coroutines.flow.Flow

sealed interface Availability {
    data object Ready : Availability

    /** The phone supports the model but still has to fetch it. */
    data object Downloadable : Availability
    data class Unavailable(val reason: String) : Availability
}

sealed interface AiModelProvider {
    val id: String
    val displayName: String

    /** One line that says where the text goes. */
    val privacy: String
    val maxPromptTokens: Int

    suspend fun availability(): Availability
}

interface OnDeviceProvider : AiModelProvider {
    fun generate(prompt: PlainPrompt): Flow<String>
}

/** Accepts only redacted text, so private values cannot be passed to it by mistake. */
interface CloudProvider : AiModelProvider {
    fun generate(prompt: RedactedPrompt): Flow<String>
}

class AiException(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { UNAVAILABLE, BAD_KEY, NO_CREDIT, NO_PRIVATE_PROVIDER, RATE_LIMITED, TIMEOUT, OFFLINE, BUSY, TOO_LARGE, LOW_MEMORY, FAILED }
}
