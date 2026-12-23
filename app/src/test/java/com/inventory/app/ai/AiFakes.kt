package com.inventory.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class FakeOnDevice(override val id: String = "local", var available: Availability = Availability.Ready) : OnDeviceProvider {
    override val displayName = "Fake $id"
    override val privacy = "Offline"
    override val maxPromptTokens = 3000
    val prompts = mutableListOf<PlainPrompt>()
    var chunks: Flow<String> = flow { emit("It is "); emit("here [#1]") }
    override suspend fun availability() = available
    override fun generate(prompt: PlainPrompt): Flow<String> { prompts += prompt; return chunks }
}

class FakeCloud(var available: Availability = Availability.Ready) : CloudProvider {
    override val id = "cloud"
    override val displayName = "Fake cloud"
    override val privacy = "Cloud"
    override val maxPromptTokens = 8000
    val prompts = mutableListOf<RedactedPrompt>()
    var chunks: Flow<String> = flow { emit("Serial [SERI"); emit("AL_1] [#1]") }
    override suspend fun availability() = available
    override fun generate(prompt: RedactedPrompt): Flow<String> { prompts += prompt; return chunks }
}
