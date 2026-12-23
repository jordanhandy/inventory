package com.inventory.app.backup

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.SyncMetaEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
    private val second = FakeDestination()
    private var now = 1_800_000_000_000L
    private val runner by lazy { BackupRunner(engine, store, secrets, { if (it.id == "b") second else folder }, { now }) }

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        store.save(BackupSettings(destinations = listOf(BackupTarget("a", "Folder", "content://a")), retentionCount = 2))
    }

    @After fun tearDown() = db.close()

    @Test fun `automatic runs keep the newest and never touch other files`() = runTest {
        folder.files["holiday.zip"] = byteArrayOf(1)
        folder.files["inventory-auto-ffffff-20200101-000000.zip"] = byteArrayOf(1)
        runner.run("a", automatic = false)
        repeat(4) { now += 60_000; runner.run("a", automatic = true) }

        val tag = store.settings().installTag
        assertEquals(2, folder.files.keys.count { it.startsWith("inventory-auto-$tag-") })
        assertEquals(1, folder.files.keys.count { it.startsWith("inventory-manual-") })
        assertTrue("holiday.zip" in folder.files)
        assertTrue("inventory-auto-ffffff-20200101-000000.zip" in folder.files)
        assertTrue(store.lastResult("a")!!.success)
        assertEquals(6L, store.lastResult("a")!!.sizeBytes)
    }

    @Test fun `failed verification keeps older backups and removes the partial file`() = runTest {
        repeat(2) { now += 60_000; runner.run("a", automatic = true) }
        val before = folder.files.keys.toSet()
        engine.verifyFailure = BackupException(BackupException.Reason.DAMAGED, "bad copy")
        now += 60_000

        assertTrue(runCatching { runner.run("a", automatic = true) }.isFailure)

        assertEquals(before, folder.files.keys.toSet())
        assertEquals("bad copy", store.lastResult("a")!!.error)
    }

    @Test fun `leftover partial from a killed run is removed`() = runTest {
        runner.run("a", automatic = true)
        val stale = "inventory-auto-${store.settings().installTag}-20200101-000000.zip.partial"
        folder.files[stale] = byteArrayOf(1)
        now += 60_000
        runner.run("a", automatic = true)
        assertFalse(stale in folder.files)
    }

    @Test fun `folder without rename support still gets a finished backup`() = runTest {
        folder = FakeDestination(canRename = false)
        runner.run("a", automatic = true)
        assertEquals(1, folder.files.size)
        assertTrue(folder.files.keys.single().endsWith(".zip"))
        assertEquals("backup", folder.files.values.single().decodeToString())
    }

    @Test fun `encryption uses the saved passphrase and refuses to run without it`() = runTest {
        store.save(store.settings().copy(encrypt = true))
        assertTrue(runCatching { runner.run("a", automatic = true) }.isFailure)
        assertTrue(folder.files.isEmpty())

        secrets.put(BACKUP_PASSPHRASE, "secret")
        runner.run("a", automatic = true)
        assertEquals("secret", engine.lastPassphrase)
        assertTrue(folder.files.keys.single().endsWith(".invbackup"))
    }

    @Test fun `a run that starts while another is verifying is refused and changes nothing`() = runTest {
        var refused: Throwable? = null
        engine.onVerify = {
            engine.onVerify = {}
            refused = runCatching { runner.run("a", automatic = false) }.exceptionOrNull()
        }
        runner.run("a", automatic = false)

        assertEquals(BackupException.Reason.BUSY, (refused as? BackupException)?.reason)
        assertEquals(1, folder.files.size)
        assertTrue(store.lastResult("a")!!.success)
    }

    @Test fun `a new backup is never pruned even when older files have later dates`() = runTest {
        val tag = store.settings().installTag
        listOf("20990101-000000", "20990102-000000").forEach { folder.files["inventory-auto-$tag-$it.zip"] = byteArrayOf(1) }
        runner.run("a", automatic = true)
        assertEquals(1, folder.files.keys.count { !it.contains("-2099") })
        assertEquals(2, folder.files.size)
    }

    @Test fun `an unfinished copy from a killed run is removed but a good one stays`() = runTest {
        val tag = store.settings().installTag
        val name = "inventory-manual-$tag-20200101-000000.zip"
        folder.files[name] = byteArrayOf(1)
        folder.files["$name.partial"] = byteArrayOf(1)
        engine.damaged = byteArrayOf(1)
        runner.run("a", automatic = true)
        assertEquals(1, folder.files.size)

        folder.files[name] = byteArrayOf(2)
        folder.files["$name.partial"] = byteArrayOf(2)
        now += 60_000
        runner.run("a", automatic = true)
        assertTrue(name in folder.files)
        assertFalse("$name.partial" in folder.files)
    }

    @Test fun `provider error text is not recorded`() = runTest {
        engine.failure = java.io.IOException("content://SECRET/tree is gone")
        assertTrue(runCatching { runner.run("a", automatic = true) }.isFailure)
        assertFalse(store.lastResult("a")!!.error!!.contains("SECRET"))
    }

    private suspend fun addSecond() = store.save(store.settings().let { it.copy(destinations = it.destinations + BackupTarget("b", "NAS", "content://b")) })

    @Test fun `each destination has its own files, limit and result`() = runTest {
        addSecond()
        repeat(3) { now += 60_000; runner.run("a", automatic = true) }
        runner.run("b", automatic = true)
        assertEquals(2, folder.files.size)
        assertEquals(1, second.files.size)

        engine.verifyFailure = BackupException(BackupException.Reason.DAMAGED, "bad copy")
        now += 60_000
        assertTrue(runCatching { runner.run("b", automatic = true) }.isFailure)
        assertFalse(store.lastResult("b")!!.success)
        assertTrue(store.lastResult("a")!!.success)
    }

    @Test fun `an automatic run waits for the one before it`() = runTest {
        addSecond()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        engine.onVerify = { engine.onVerify = {}; started.complete(Unit); gate.await() }
        val first = async { runner.run("a", automatic = true) }
        started.await()
        val next = async { runner.run("b", automatic = true) }
        withContext(Dispatchers.Default) { delay(200) }
        assertTrue(second.files.isEmpty())
        gate.complete(Unit)
        assertTrue(first.await().success && next.await().success)
        assertEquals(1, second.files.size)
    }

    @Test fun `a removed destination is refused`() = runTest {
        val error = runCatching { runner.run("gone", automatic = true) }.exceptionOrNull()
        assertEquals(BackupException.Reason.NOT_CONFIGURED, (error as? BackupException)?.reason)
    }

    @Test fun `the folder of an older version becomes the first destination`() = runTest {
        val dao = db.syncMetaDao()
        dao.put(SyncMetaEntity("backup.settings", """{"enabled":true,"unmeteredOnly":true,"retentionCount":7,"folderUri":"content://tree/primary%3ABackups","installTag":"abc123"}"""))
        dao.put(SyncMetaEntity("backup.last_result", """{"at":5,"success":true}"""))
        val settings = store.settings()
        assertEquals(listOf(BackupTarget(FIRST_TARGET, "Backups", "content://tree/primary%3ABackups", unmeteredOnly = true)), settings.destinations)
        assertEquals(listOf(true, 7, "abc123"), listOf(settings.enabled, settings.retentionCount, settings.installTag))
        assertEquals(5L, store.lastResult(FIRST_TARGET)!!.at)
        store.save(settings.copy(destinations = emptyList()))
        assertTrue(store.settings().destinations.isEmpty())
    }

    @Test fun `saved backups are listed newest first, whoever made them`() {
        val names = listOf(
            "inventory-auto-aaaaaa-20260101-020304.zip", "inventory-manual-bbbbbb-20270101-000000.invbackup",
            "inventory-auto-aaaaaa-20260202-000000.zip.partial", "notes.txt",
        )
        val found = savedBackups(names.map { BackupFile(it, it) })
        assertEquals(listOf(names[1], names[0]), found.map { it.file.name })
        assertEquals(listOf(true, false), found.map { it.encrypted })
        assertEquals(java.time.Instant.parse("2026-01-01T02:03:04Z").toEpochMilli(), found[1].at)
    }
}
