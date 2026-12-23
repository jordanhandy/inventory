package com.inventory.app.ai

import com.inventory.app.ai.AiException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream

/** The native library behind one interface, so the guards around it can be tested without it. */
interface LlmRuntime {
    suspend fun load(path: String)
    fun generate(system: String, user: String): Flow<String>
    suspend fun close()
}

class LocalQwenProvider(
    private val store: LocalModelStore,
    private val supportedProcessor: Boolean,
    private val availableMemory: () -> Long,
    private val scope: CoroutineScope,
    private val runtime: LlmRuntime,
    private val idleMs: Long = 5 * 60_000,
) : OnDeviceProvider {
    override val id = "qwen"
    override val displayName = "Local model"
    override val privacy = "Offline, on this phone"
    override val maxPromptTokens = 2_000

    /** Held while loading, answering, or changing the file. */
    private val lock = Mutex()
    private var loaded = false
    private var idle: Job? = null

    fun model(): LocalModel? = store.current()

    override suspend fun availability(): Availability = when {
        !supportedProcessor -> Availability.Unavailable("This phone's processor is not supported")
        withContext(Dispatchers.IO) { store.current() } == null -> Availability.Unavailable("Import a .litertlm model first")
        else -> Availability.Ready
    }

    override fun generate(prompt: PlainPrompt): Flow<String> = flow {
        lock.withLock {
            idle?.cancel()
            try {
                if (!loaded) load()
                emitAll(runtime.generate(prompt.system, prompt.user))
            } finally {
                idle = scope.launch { delay(idleMs); lock.withLock { close() } }
            }
        }
    }

    private suspend fun load() {
        val model = store.current() ?: throw AiException(Reason.UNAVAILABLE, "Import a .litertlm model first")
        if (availableMemory() < model.sizeBytes + WORKING_MEMORY_BYTES) {
            throw AiException(Reason.LOW_MEMORY, "Not enough free memory for this model. Close other apps and try again.")
        }
        try {
            // Finish even when the question is cancelled, or the engine would stay open with nobody to close it.
            withContext(NonCancellable) { runtime.load(store.file(model).path) }
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw AiException(Reason.LOW_MEMORY, "Not enough free memory for this model. Close other apps and try again.")
        } catch (_: Throwable) { // Includes UnsatisfiedLinkError, which is not an Exception.
            throw AiException(Reason.FAILED, "The model could not be loaded. It may be damaged or made for another version.")
        }
    }

    /** Frees the memory unless an answer is being written. */
    fun releaseIfIdle() {
        scope.launch {
            if (lock.tryLock()) try { close() } finally { lock.unlock() }
        }
    }

    suspend fun import(input: InputStream, name: String, sizeBytes: Long?, expectedSha256: String?): LocalModel {
        val staged = runInterruptible(Dispatchers.IO) { store.stage(input, name, sizeBytes, expectedSha256) }
        return withContext(NonCancellable) {
            lock.withLock { close(); withContext(Dispatchers.IO) { store.commit(staged) } }
        }
    }

    suspend fun delete() = withContext(NonCancellable) {
        lock.withLock { close(); withContext(Dispatchers.IO) { store.delete() } }
    }

    private suspend fun close() {
        if (!loaded) return
        loaded = false
        withContext(NonCancellable) { runtime.close() }
    }

    private companion object {
        const val WORKING_MEMORY_BYTES = 1L shl 30
    }
}
