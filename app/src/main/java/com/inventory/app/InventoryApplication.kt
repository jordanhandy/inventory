package com.inventory.app

import android.app.Application
import com.inventory.app.server.LanBackups
import com.inventory.app.server.LanServerDependencies
import com.inventory.app.server.LanServerService
import com.inventory.app.server.LanSync

class InventoryApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        LanServerService.dependenciesProvider = {
            LanServerDependencies(
                repository = container.repository,
                blobStore = container.blobStore,
                importCoordinator = container.importCoordinator,
                thumbnailGenerator = container.thumbnailGenerator,
                backups = LanBackups(container.backupEngine, container.backupSettings),
                ai = container.aiEngine,
                sync = LanSync(container.syncEngine, container.syncSettings, container.appScope),
                currencySettings = container.currencySettings,
            )
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Only leaving the screen is not a shortage, and loading the model again takes seconds.
        if (level != TRIM_MEMORY_UI_HIDDEN) container.localModel.releaseIfIdle()
    }
}
