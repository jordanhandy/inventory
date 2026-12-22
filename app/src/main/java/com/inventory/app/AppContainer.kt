package com.inventory.app

import android.content.Context
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.AndroidThumbnailGenerator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.ThumbnailGenerator
import java.io.File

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
}
