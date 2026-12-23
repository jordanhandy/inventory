package com.inventory.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        LocationEntity::class,
        LabelEntity::class,
        ItemEntity::class,
        ItemFtsEntity::class,
        ItemLabelCrossRef::class,
        AttachmentEntity::class,
        ServerTokenEntity::class,
        SyncMetaEntity::class,
    ],
    version = InventoryDatabase.SCHEMA_VERSION,
    exportSchema = true,
)
abstract class InventoryDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun labelDao(): LabelDao
    abstract fun itemDao(): ItemDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun serverTokenDao(): ServerTokenDao
    abstract fun syncMetaDao(): SyncMetaDao
    abstract fun snapshotDao(): SnapshotDao

    companion object {
        const val SCHEMA_VERSION = 1
        const val DATABASE_NAME = "inventory.db"

        fun build(context: Context, name: String = DATABASE_NAME): InventoryDatabase =
            Room.databaseBuilder(context.applicationContext, InventoryDatabase::class.java, name)
                .build()

        fun inMemory(context: Context): InventoryDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, InventoryDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
