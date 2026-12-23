package com.inventory.app.backup

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupRunnerTest {
    private lateinit var db: InventoryDatabase
    private lateinit var store: BackupSettingsStore
    private val engine = FakeBackupEngine()
    private val secrets = FakeSecretStore()
    private var folder = FakeDestination()
    private var now = 1_800_000_000_000L
    private val runner by lazy { BackupRunner(engine, store, secrets, { folder }, { now }) }

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        store.save(BackupSettings(folderUri = "content://folder", retentionCount = 2))
    }

    @After fun tearDown() = db.close()

    @Test fun `automatic runs keep the newest and never touch other files`() = runTest {
        folder.files["holiday.zip"] = byteArrayOf(1)
        folder.files["inventory-auto-ffffff-20200101-000000.zip"] = byteArrayOf(1)
        runner.run(automatic = false)
        repeat(4) { now += 60_000; runner.run(automatic = true) }

        val tag = store.settings().installTag
        assertEquals(2, folder.files.keys.count { it.startsWith("inventory-auto-$tag-") })
        assertEquals(1, folder.files.keys.count { it.startsWith("inventory-manual-") })
        assertTrue("holiday.zip" in folder.files)
        assertTrue("inventory-auto-ffffff-20200101-000000.zip" in folder.files)
        assertTrue(store.lastResult()!!.success)
        assertEquals(6L, store.lastResult()!!.sizeBytes)
    }

    @Test fun `failed verification keeps older backups and removes the partial file`() = runTest {
        repeat(2) { now += 60_000; runner.run(automatic = true) }
        val before = folder.files.keys.toSet()
        engine.verifyFailure = BackupException(BackupException.Reason.DAMAGED, "bad copy")
        now += 60_000

        assertTrue(runCatching { runner.run(automatic = true) }.isFailure)

        assertEquals(before, folder.files.keys.toSet())
        assertEquals("bad copy", store.lastResult()!!.error)
    }

    @Test fun `leftover partial from a killed run is removed`() = runTest {
        runner.run(automatic = true)
        val stale = "inventory-auto-${store.settings().installTag}-20200101-000000.zip.partial"
        folder.files[stale] = byteArrayOf(1)
        now += 60_000
        runner.run(automatic = true)
        assertFalse(stale in folder.files)
    }

    @Test fun `folder without rename support still gets a finished backup`() = runTest {
        folder = FakeDestination(canRename = false)
        runner.run(automatic = true)
        assertEquals(1, folder.files.size)
        assertTrue(folder.files.keys.single().endsWith(".zip"))
        assertEquals("backup", folder.files.values.single().decodeToString())
    }

    @Test fun `encryption uses the saved passphrase and refuses to run without it`() = runTest {
        store.save(store.settings().copy(encrypt = true))
        assertTrue(runCatching { runner.run(automatic = true) }.isFailure)
        assertTrue(folder.files.isEmpty())

        secrets.put(BACKUP_PASSPHRASE, "secret")
        runner.run(automatic = true)
        assertEquals("secret", engine.lastPassphrase)
        assertTrue(folder.files.keys.single().endsWith(".invbackup"))
    }

    @Test fun `a run that starts while another is verifying is refused and changes nothing`() = runTest {
        var second: Throwable? = null
        engine.onVerify = {
            engine.onVerify = {}
            second = runCatching { runner.run(automatic = true) }.exceptionOrNull()
        }
        runner.run(automatic = false)

        assertEquals(BackupException.Reason.BUSY, (second as? BackupException)?.reason)
        assertEquals(1, folder.files.size)
        assertTrue(store.lastResult()!!.success)
    }

    @Test fun `a new backup is never pruned even when older files have later dates`() = runTest {
        val tag = store.settings().installTag
        listOf("20990101-000000", "20990102-000000").forEach { folder.files["inventory-auto-$tag-$it.zip"] = byteArrayOf(1) }
        runner.run(automatic = true)
        assertEquals(1, folder.files.keys.count { !it.contains("-2099") })
        assertEquals(2, folder.files.size)
    }

    @Test fun `an unfinished copy from a killed run is removed but a good one stays`() = runTest {
        val tag = store.settings().installTag
        val name = "inventory-manual-$tag-20200101-000000.zip"
        folder.files[name] = byteArrayOf(1)
        folder.files["$name.partial"] = byteArrayOf(1)
        engine.damaged = byteArrayOf(1)
        runner.run(automatic = true)
        assertEquals(1, folder.files.size)

        folder.files[name] = byteArrayOf(2)
        folder.files["$name.partial"] = byteArrayOf(2)
        now += 60_000
        runner.run(automatic = true)
        assertTrue(name in folder.files)
        assertFalse("$name.partial" in folder.files)
    }

    @Test fun `provider error text is not recorded`() = runTest {
        engine.failure = java.io.IOException("content://SECRET/tree is gone")
        assertTrue(runCatching { runner.run(automatic = true) }.isFailure)
        assertFalse(store.lastResult()!!.error!!.contains("SECRET"))
    }
}
