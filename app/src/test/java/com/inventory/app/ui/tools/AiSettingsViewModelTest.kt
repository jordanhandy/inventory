package com.inventory.app.ui.tools

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.FakeCloud
import com.inventory.app.ai.InventoryRetriever
import com.inventory.app.ai.LlmRuntime
import com.inventory.app.ai.LocalModelStore
import com.inventory.app.ai.LocalQwenProvider
import com.inventory.app.ai.OPENROUTER_KEY
import com.inventory.app.backup.FakeSecretStore
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.model.Item
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AiSettingsViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: InventoryDatabase
    private lateinit var settings: AiSettingsStore
    private lateinit var vm: AiSettingsViewModel
    private val secrets = FakeSecretStore()

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        settings = AiSettingsStore(db.syncMetaDao())
        val repo = FakeInventoryRepository()
        runBlocking {
            repo.upsertItem(Item(id = "a", name = "A", customFields = mapOf("Colour" to "red", "Lent to" to "x"), createdAt = 1, updatedAt = 1))
            repo.upsertItem(Item(id = "b", name = "B", customFields = mapOf("colour" to "blue"), createdAt = 1, updatedAt = 1))
        }
        val runtime = object : LlmRuntime {
            override suspend fun load(path: String) = Unit
            override fun generate(system: String, user: String) = emptyFlow<String>()
            override suspend fun close() = Unit
        }
        val local = LocalQwenProvider(LocalModelStore(temp.root, temp.newFolder()) { 1L shl 40 }, true, { 1L shl 40 }, CoroutineScope(Dispatchers.Unconfined), runtime)
        val engine = AiQueryEngine(InventoryRetriever(repo), settings, listOf(local, FakeCloud()))
        vm = AiSettingsViewModel(settings, secrets, engine, repo, local, downloadNano = {})
    }

    @After fun tearDown() {
        runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        db.close()
    }

    private suspend fun await(match: (AiSettingsUiState) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.uiState.first(match) }
    }

    @Test fun `lists each custom field once, all private at first`() = runBlocking {
        val state = await { it.loaded }
        assertEquals(listOf("Colour", "Lent to"), state.fieldNames)
        assertTrue(state.settings.shareableFields.isEmpty())
        vm.setShareable("Colour", true)
        assertEquals(setOf("colour"), await { it.settings.shareableFields.isNotEmpty() }.settings.shareableFields)
        vm.setShareable("Colour", false)
        await { it.settings.shareableFields.isEmpty() }
        Unit
    }

    @Test fun `the saved key never enters the screen state`() = runBlocking {
        vm.saveKey("  sk-or-123 ")
        val state = await { it.hasKey }
        assertEquals("sk-or-123", secrets.get(OPENROUTER_KEY))
        assertFalse(state.toString().contains("sk-or"))
        vm.removeKey()
        await { !it.hasKey }
        assertNull(secrets.get(OPENROUTER_KEY))
    }

    @Test fun `turning the cloud off also stops using it`() = runBlocking {
        settings.update { it.copy(cloudEnabled = true, providerId = "cloud") }
        vm.refresh(); await { it.settings.cloudEnabled }
        vm.setCloudEnabled(false)
        await { it.loaded && !it.settings.cloudEnabled }
        assertNull(settings.settings().providerId)
    }

    @Test fun `importing shows the model and a bad file shows why`() = runBlocking {
        vm.importModel({ "nope nope nope".byteInputStream() }, "bad.gguf", null, "")
        assertTrue(await { it.message != null }.message!!.contains(".litertlm"))
        vm.importModel({ "LITERTLM-data".byteInputStream() }, "good.litertlm", null, "")
        assertEquals("good.litertlm", await { it.model != null }.model!!.name)
        vm.deleteModel()
        await { it.model == null }
        Unit
    }

    @Test fun `a blank model name is refused`() = runBlocking {
        await { it.loaded }
        vm.setCloudModel("  ")
        await { it.message != null }
        assertTrue(settings.settings().cloudModel.isNotBlank())
    }
}
