package com.inventory.app.ai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** Thin wrapper over LiteRT-LM. One thread owns the engine, as its documentation asks. */
class LiteRtRuntime(private val cacheDir: File) : LlmRuntime {
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var engine: Engine? = null

    override suspend fun load(path: String) = withContext(thread) {
        cacheDir.mkdirs()
        // ponytail: processor only. The GPU is faster but depends on each phone's driver; add a setting if answers are too slow.
        val next = Engine(EngineConfig(path, Backend.CPU(), maxNumTokens = CONTEXT_TOKENS, cacheDir = cacheDir.path))
        try {
            next.initialize()
        } catch (e: Throwable) {
            runCatching { next.close() }
            throw e
        }
        engine = next
    }

    override fun generate(system: String, user: String): Flow<String> = flow {
        val conversation = checkNotNull(engine).createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                samplerConfig = SamplerConfig(topK = 20, topP = 0.8, temperature = 0.3),
                maxOutputToken = ANSWER_TOKENS,
                thinkingConfig = ThinkingConfig(enableThinking = false),
            ),
        )
        val answer = callbackAnswer(
            start = { onText, onEnd ->
                conversation.sendMessageAsync(
                    user,
                    object : MessageCallback {
                        override fun onMessage(message: Message) = onText(message.toString())
                        override fun onDone() = onEnd(null)
                        override fun onError(throwable: Throwable) = onEnd(throwable)
                    },
                )
            },
            cancel = conversation::cancelProcess,
            close = conversation::close,
        )
        emitAll(answer)
    }.flowOn(thread)

    override suspend fun close() = withContext(thread) {
        engine?.close()
        engine = null
    }

    private companion object {
        const val CONTEXT_TOKENS = 4096
        const val ANSWER_TOKENS = 800
    }
}

/** Turns the library's callbacks into a flow. [close] runs only after the native side has reported its end. */
internal fun callbackAnswer(
    start: (onText: (String) -> Unit, onEnd: (Throwable?) -> Unit) -> Unit,
    cancel: () -> Unit,
    close: () -> Unit,
): Flow<String> = flow {
    val finished = CompletableDeferred<Unit>()
    val chunks = Channel<String>(Channel.UNLIMITED)
    try {
        try {
            start({ chunks.trySend(it) }) { error -> finished.complete(Unit); chunks.close(error) }
        } catch (e: Throwable) {
            finished.complete(Unit) // Nothing was started, so no callback will come.
            throw e
        }
        for (chunk in chunks) emit(chunk)
    } finally {
        withContext(NonCancellable) {
            // Closing while native code still writes would crash the app, so wait until it has stopped.
            if (!finished.isCompleted) { cancel(); finished.await() }
            close()
        }
    }
}
