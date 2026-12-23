package com.inventory.app.ui.tools

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.backup.BACKUP_PASSPHRASE
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.BackupRunner
import com.inventory.app.backup.BackupSettings
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.FakeBackupEngine
import com.inventory.app.backup.FakeDestination
import com.inventory.app.backup.FakeSecretStore
import com.inventory.app.data.InventoryDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupsViewModelTest {
    private lateinit var db: InventoryDatabase
    private lateinit var store: BackupSettingsStore
    private val engine = FakeBackupEngine()
    private val secrets = FakeSecretStore()
    private val scheduled = mutableListOf<BackupSettings>()
    private val cancelled = mutableListOf<String>()
    private val released = mutableListOf<String>()
    private lateinit var vm: BackupsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        vm = BackupsViewModel(store, BackupRunner(engine, store, secrets, { if (it.name == "Bad") throw IOException("gone") else FakeDestination() }), engine, secrets, scheduled::add, cancelled::add, released::add)
    }

    @After fun tearDown() {
        // Closing Room while the view model still uses it can deadlock.
        runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        db.close()
    }

    private suspend fun await(match: (BackupsUiState) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.uiState.first(match) }
    }

    @Test fun `changing settings saves and reschedules`() = runTest {
        await { it.loaded }
        add("One")
        vm.update { it.copy(chargingOnly = true, enabled = true) }
        await { it.settings.enabled }
        assertTrue(store.settings().enabled)
        assertTrue(scheduled.last().enabled)
    }

    @Test fun `encryption needs a passphrase of eight characters`() = runTest {
        await { it.loaded }
        vm.setPassphrase("short")
        await { it.message != null }
        assertFalse(store.settings().encrypt)
        vm.setPassphrase("long enough")
        await { it.settings.encrypt }
        assertEquals("long enough", secrets.get(BACKUP_PASSPHRASE))
    }

    @Test fun `encrypted restore asks for a passphrase and ignores the saved one`() = runTest {
        secrets.put(BACKUP_PASSPHRASE, "current")
        engine.failure = BackupException(BackupException.Reason.PASSPHRASE_REQUIRED, "encrypted")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, null)
        await { it.restore == RestoreState.NEEDS_PASSPHRASE }

        engine.failure = null
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, "older")
        await { it.restore == RestoreState.DONE }
        assertEquals("older", engine.lastPassphrase)
    }

    @Test fun `failed restore says nothing changed`() = runTest {
        engine.failure = BackupException(BackupException.Reason.DAMAGED, "Backup is damaged")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, null)
        val state = await { it.message != null }
        assertEquals("Backup is damaged. Your inventory was not changed.", state.message)
        assertEquals(RestoreState.IDLE, state.restore)
    }

    private suspend fun add(vararg names: String) = names.forEach { name ->
        vm.addFolder("content://$name", name)
        await { s -> s.settings.destinations.any { it.name == name } }
    }

    @Test fun `back up now covers every destination and names the one that failed`() = runTest {
        await { it.loaded }
        add("One", "Bad", "Two")
        vm.backUp()
        val state = await { it.last.size == 3 && it.backingUp == null && it.message != null }
        val ok = state.settings.destinations.associate { it.name to state.last.getValue(it.id).success }
        assertEquals(mapOf("One" to true, "Bad" to false, "Two" to true), ok)
        assertTrue(state.message, state.message!!.startsWith("2 of 3 backups finished. Bad: "))
    }

    @Test fun `one destination can be backed up alone`() = runTest {
        await { it.loaded }
        add("One", "Two")
        val two = vm.uiState.value.settings.destinations.single { it.name == "Two" }
        vm.backUp(two.id)
        assertEquals(setOf(two.id), await { it.message == "Backup finished" && it.last.isNotEmpty() }.last.keys)
    }

    @Test fun `the same folder is not added twice`() = runTest {
        await { it.loaded }
        add("One")
        vm.addFolder("content://One", "Again")
        assertEquals("That folder is already a destination", await { it.message != null }.message)
        assertEquals(1, store.settings().destinations.size)
    }

    @Test fun `removing the last destination cancels its job and turns the schedule off`() = runTest {
        await { it.loaded }
        add("One")
        vm.update { it.copy(enabled = true) }
        val id = await { it.settings.enabled }.settings.destinations.single().id
        vm.removeTarget(id)
        val state = await { it.settings.destinations.isEmpty() }
        assertFalse(state.settings.enabled)
        assertEquals(listOf(id), cancelled)
        assertEquals(listOf("content://One"), released)
    }

    @Test fun `changing a folder gives up the old one, but not when the new one is taken`() = runTest {
        await { it.loaded }
        add("One", "Two")
        val one = vm.uiState.value.settings.destinations.first()
        vm.editTarget(one.copy(folderUri = "content://Two"))
        await { it.message != null }
        assertTrue(released.isEmpty())
        vm.editTarget(one.copy(folderUri = "content://Three"))
        await { s -> s.settings.destinations.any { it.folderUri == "content://Three" } }
        assertEquals(listOf("content://One"), released)
        assertTrue(cancelled.isEmpty())
    }

    @Test fun `editing keeps the other destinations`() = runTest {
        await { it.loaded }
        add("One", "Two")
        val one = vm.uiState.value.settings.destinations.first()
        vm.editTarget(one.copy(name = "Renamed", unmeteredOnly = true))
        assertEquals(listOf("Renamed", "Two"), await { s -> s.settings.destinations.any { it.name == "Renamed" } }.settings.destinations.map { it.name })
        assertTrue(scheduled.last().destinations.first().unmeteredOnly)
    }

    @Test fun `wrong passphrase asks again and says so in the dialog`() = runTest {
        engine.failure = BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, "typo")
        val state = await { it.restore == RestoreState.WRONG_PASSPHRASE }
        assertEquals(null, state.message)
    }
}
