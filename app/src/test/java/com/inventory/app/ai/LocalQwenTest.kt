package com.inventory.app.ai

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LocalQwenTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir by lazy { File(temp.root, "models") }
    private val cache by lazy { File(temp.root, "cache") }
    private var free = 1L shl 40
    private val store by lazy { LocalModelStore(dir, cache) { free } }
    private val bytes = "LITERTLM".toByteArray() + ByteArray(5000) { it.toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeRuntime : LlmRuntime {
        var loads = 0
        var closes = 0
        var failLoad: Throwable? = null
        var output: Flow<String> = flow { emit("a"); emit("b") }
        var loadMs = 0L
        override suspend fun load(path: String) { failLoad?.let { throw it }; delay(loadMs); loads++ }
        override fun generate(system: String, user: String) = output
        override suspend fun close() { closes++ }
    }

    private val runtime = FakeRuntime()
    private var memory = 1L shl 40

    private fun TestScope.provider(abi: Boolean = true) =
        LocalQwenProvider(store, abi, { memory }, backgroundScope, runtime, idleMs = 1_000)

    private val prompt = runBlocking {
        PlainPrompt.build(InventoryRetriever(FakeInventoryRepository()).retrieve("x"), "x", emptyList(), LocalDate.now(), 3000)
    }

    @Test fun `import keeps the file and reports its hash`() {
        val model = store.commit(store.stage(bytes.inputStream(), "Qwen3.litertlm", bytes.size.toLong(), " ${hash.uppercase()} "))
        assertEquals(LocalModel("Qwen3.litertlm", bytes.size.toLong(), hash), model)
        assertEquals(model, LocalModelStore(dir, cache) { free }.current())
        assertTrue(store.file(model).readBytes().contentEquals(bytes))
        store.delete()
        assertNull(store.current())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun `another model never meets the files made for the old one`() {
        fun prepared() = File(cache.apply { mkdirs() }, "old.xnnpack_cache").apply { writeText("weights") }
        val old = store.commit(store.stage(bytes.inputStream(), "old", null, null))
        prepared()
        val new = store.commit(store.stage((bytes + 1).inputStream(), "new", null, null))
        assertNotEquals("the library remembers its cache by path", store.file(old), store.file(new))
        assertFalse(store.file(old).exists())
        assertFalse(cache.exists())
        prepared()
        store.delete()
        assertFalse(cache.exists())
    }

    @Test fun `a refused import leaves no file behind and keeps the old model`() {
        store.commit(store.stage(bytes.inputStream(), "old", null, null))
        val broken = object : InputStream() {
            var left = 100
            override fun read() = if (left-- > 0) "LITERTLM"[(99 - left).coerceAtMost(7)].code else throw IOException("unplugged")
        }
        assertThrows(IllegalArgumentException::class.java) { store.stage("GGUF1234567".byteInputStream(), "bad", null, null) }
        assertThrows(IllegalArgumentException::class.java) { store.stage(bytes.inputStream(), "bad", null, "00") }
        assertThrows(IOException::class.java) { store.stage(broken, "bad", null, null) }
        free = bytes.size.toLong()
        assertThrows(InsufficientStorageException::class.java) { store.stage(bytes.inputStream(), "big", bytes.size.toLong(), null) }
        assertThrows(InsufficientStorageException::class.java) { store.stage(bytes.inputStream(), "unknown size", null, null) }
        assertEquals("old", store.current()!!.name)
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test fun `a file of another kind is refused before it is copied`() {
        var served = 0L
        val huge = object : InputStream() {
            override fun read() = 'x'.code.also { served++ }
            override fun read(b: ByteArray, off: Int, len: Int) = if (served > 50_000_000) -1 else len.also { served += it }
        }
        assertThrows(IllegalArgumentException::class.java) { store.stage(huge, "photo.jpg", null, null) }
        assertTrue("$served bytes read", served < 1_000)
    }

    @Test fun `an import cut off by the end of the app is cleaned up at the next start`() {
        dir.mkdirs(); File(dir, "import.part").writeText("half")
        LocalModelStore(dir, cache) { free }
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test(timeout = 10_000) fun `a library call that fails at once does not hang`() = runBlocking {
        var closed = 0
        val answer = callbackAnswer(start = { _, _ -> error("native") }, cancel = {}, close = { closed++ })
        assertEquals("native", runCatching { answer.toList() }.exceptionOrNull()?.message)
        assertEquals(1, closed)
    }

    @Test fun `stopping waits for the library before closing`() = runBlocking {
        val events = mutableListOf<String>()
        lateinit var end: (Throwable?) -> Unit
        val answer = callbackAnswer(
            start = { onText, onEnd -> end = onEnd; onText("a") },
            cancel = { events += "cancel"; end(null) }, close = { events += "close" },
        )
        assertEquals("a", answer.first())
        assertEquals(listOf("cancel", "close"), events)
    }

    @Test fun `availability explains what is missing`() = runTest {
        assertTrue(provider(abi = false).availability().let { it is Availability.Unavailable && "processor" in it.reason })
        assertTrue(provider().availability().let { it is Availability.Unavailable && "Import" in it.reason })
        provider().import(bytes.inputStream(), "m", null, null)
        assertEquals(Availability.Ready, provider().availability())
    }

    @Test fun `too little memory is refused before loading`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        memory = 1000
        val e = runCatching { provider.generate(prompt).toList() }.exceptionOrNull() as AiException
        assertEquals(AiException.Reason.LOW_MEMORY, e.reason)
        assertEquals(0, runtime.loads)
    }

    @Test fun `the model loads once and is released when idle`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        assertEquals(listOf("a", "b"), provider.generate(prompt).toList())
        provider.generate(prompt).toList()
        assertEquals(1, runtime.loads)
        advanceTimeBy(900); runCurrent()
        assertEquals(0, runtime.closes)
        advanceTimeBy(200); runCurrent()
        assertEquals(1, runtime.closes)
        provider.generate(prompt).toList()
        assertEquals(2, runtime.loads)
    }

    @Test fun `memory pressure never closes a model that is answering`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        val finish = CompletableDeferred<Unit>()
        runtime.output = flow { emit("a"); finish.await(); emit("b") }
        val job = backgroundScope.launch { provider.generate(prompt).collect() }
        runCurrent()
        provider.releaseIfIdle(); runCurrent()
        assertEquals(0, runtime.closes)
        finish.complete(Unit); job.join()
        provider.releaseIfIdle(); runCurrent()
        assertEquals(1, runtime.closes)
    }

    @Test fun `a cancelled answer does not block the next one`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        runtime.output = flow { emit("a"); awaitCancellation() }
        val job = backgroundScope.launch { provider.generate(prompt).collect() }
        runCurrent(); job.cancel(); runCurrent()
        runtime.output = flow { emit("next") }
        assertEquals(listOf("next"), provider.generate(prompt).toList())
    }

    @Test fun `cancelling during loading keeps track of the loaded model`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        runtime.loadMs = 500
        val job = backgroundScope.launch { provider.generate(prompt).collect() }
        runCurrent(); job.cancel(); job.join()
        assertEquals(1, runtime.loads)
        provider.delete()
        assertEquals(1, runtime.closes)
    }

    @Test fun `a model that cannot be loaded is a clear error, even for a missing native library`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        runtime.failLoad = UnsatisfiedLinkError("x")
        val e = runCatching { provider.generate(prompt).toList() }.exceptionOrNull() as AiException
        assertEquals(AiException.Reason.FAILED, e.reason)
    }

    @Test fun `replacing or deleting the model closes the loaded one`() = runTest {
        val provider = provider().apply { import(bytes.inputStream(), "m", null, null) }
        provider.generate(prompt).toList()
        provider.import(bytes.inputStream(), "n", null, null)
        assertEquals(1, runtime.closes)
        provider.generate(prompt).toList()
        provider.delete()
        assertEquals(2, runtime.closes)
        assertTrue(provider.availability() is Availability.Unavailable)
    }

    @Test fun `ML Kit has no way to upload diagnostics`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = ComponentName(context, "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery")
        assertThrows(PackageManager.NameNotFoundException::class.java) { context.packageManager.getServiceInfo(service, 0) }
    }
}
