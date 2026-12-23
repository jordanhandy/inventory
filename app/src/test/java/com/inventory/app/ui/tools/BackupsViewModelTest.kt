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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupsViewModelTest {
    private lateinit var db: InventoryDatabase
    private lateinit var store: BackupSettingsStore
    private val engine = FakeBackupEngine()
    private val secrets = FakeSecretStore()
    private val scheduled = mutableListOf<BackupSettings>()
    private lateinit var vm: BackupsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        vm = BackupsViewModel(store, BackupRunner(engine, store, secrets, { FakeDestination() }), engine, secrets, scheduled::add)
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
        vm.update { it.copy(folderUri = "content://x", enabled = true) }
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

    @Test fun `back up now records the result`() = runTest {
        await { it.loaded }
        vm.update { it.copy(folderUri = "content://x") }
        await { it.settings.folderUri != null }
        vm.backUpNow()
        assertTrue(await { it.last != null }.last!!.success)
    }

    @Test fun `wrong passphrase asks again and says so in the dialog`() = runTest {
        engine.failure = BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, "typo")
        val state = await { it.restore == RestoreState.WRONG_PASSPHRASE }
        assertEquals(null, state.message)
    }
}
