package com.inventory.app

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.ChatDatabase
import com.inventory.app.ai.GeminiNanoProvider
import com.inventory.app.ai.InventoryRetriever
import com.inventory.app.ai.LiteRtRuntime
import com.inventory.app.ai.LocalModelStore
import com.inventory.app.ai.LocalQwenProvider
import com.inventory.app.ai.OpenRouterProvider
import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupRunner
import com.inventory.app.backup.BackupScheduler
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.BackupDestination
import com.inventory.app.backup.BackupTarget
import com.inventory.app.backup.WebDavDestination
import com.inventory.app.backup.FtpDestination
import com.inventory.app.backup.SmbDestination
import com.inventory.app.backup.parseServerAddress
import com.inventory.app.backup.passwordKey
import com.inventory.app.backup.FOLDER_ACCESS
import com.inventory.app.backup.KeystoreSecretStore
import com.inventory.app.backup.LocalBackupEngine
import com.inventory.app.backup.SafBackupDestination
import com.inventory.app.backup.SecretStore
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.data.SearchSettingsStore
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.AndroidThumbnailGenerator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.sync.MirrorRecovery
import com.inventory.app.sync.SyncEngine
import com.inventory.app.sync.SyncSettingsStore
import com.inventory.app.sync.SyncSource
import com.inventory.app.sync.WebSyncScheduler
import com.inventory.app.ui.theme.DisplaySettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: InventoryDatabase = InventoryDatabase.build(appContext)
    val repository: InventoryRepository = RoomInventoryRepository(database)
    val blobStore: MediaBlobStore = LocalMediaBlobStore(appContext.filesDir)
    val thumbnailGenerator: ThumbnailGenerator = AndroidThumbnailGenerator()
    val importCoordinator: HomeboxImportCoordinator = HomeboxImportCoordinator(
        repository = repository,
        blobStore = blobStore,
        thumbnailGenerator = thumbnailGenerator,
        tempDir = File(appContext.cacheDir, "imports"),
    )

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val secretStore: SecretStore = KeystoreSecretStore(appContext)
    val backupSettings = BackupSettingsStore(database.syncMetaDao())
    val backupEngine: BackupEngine = LocalBackupEngine(
        snapshots = InventorySnapshotStore(appContext, database),
        repository = repository,
        blobStore = blobStore,
        thumbnails = thumbnailGenerator,
        // Not cacheDir: Android may clear that in the middle of a restore.
        stagingRoot = File(appContext.filesDir, "backup-staging"),
        appVersion = appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty(),
        scope = appScope,
    )
    val backupRunner = BackupRunner(
        backupEngine, backupSettings, secretStore, { openDestination(it, secretStore.get(passwordKey(it.id))) },
    )

    fun openDestination(target: BackupTarget, password: String?): BackupDestination =
        if (target.isServer) {
            val address = parseServerAddress(target.address)
            when (address.scheme) {
                "ftps", "ftp" -> FtpDestination(address, target.user, password.orEmpty())
                "smb" -> SmbDestination(address, target.user, password.orEmpty())
                else -> WebDavDestination(address.http, target.user, password.orEmpty(), appContext.cacheDir)
            }
        } else {
            SafBackupDestination(appContext.contentResolver, Uri.parse(target.address))
        }

    val backupScheduler = BackupScheduler(appContext)

    fun releaseBackupFolder(uri: String) {
        // Android throws when the access is already gone.
        runCatching { appContext.contentResolver.releasePersistableUriPermission(Uri.parse(uri), FOLDER_ACCESS) }
    }

    val syncSettings = SyncSettingsStore(database.syncMetaDao())
    val syncEngine = SyncEngine(
        SyncSource(database), syncSettings, secretStore, blobStore, MirrorRecovery(appContext, backupEngine, blobStore, syncSettings),
    )
    val webSyncScheduler = WebSyncScheduler(appContext)

    val displaySettings = DisplaySettings(appContext)
    val currencySettings = CurrencySettingsStore(database.syncMetaDao())
    val searchSettings = SearchSettingsStore(database.syncMetaDao())
    val chats = ChatDatabase.build(appContext)
    val aiSettings = AiSettingsStore(database.syncMetaDao())
    val geminiNano = GeminiNanoProvider()
    val localModel = LocalQwenProvider(
        store = LocalModelStore(File(appContext.filesDir, "models"), File(appContext.cacheDir, "litert")),
        supportedProcessor = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" || it == "x86_64" },
        availableMemory = {
            ActivityManager.MemoryInfo().also(appContext.getSystemService(ActivityManager::class.java)::getMemoryInfo).availMem
        },
        scope = appScope,
        runtime = LiteRtRuntime(File(appContext.cacheDir, "litert")),
    )
    val aiEngine = AiQueryEngine(
        InventoryRetriever(repository), aiSettings,
        listOf(geminiNano, localModel, OpenRouterProvider(secretStore, { aiSettings.settings().cloudModel })),
    )
}
