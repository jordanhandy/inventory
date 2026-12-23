package com.inventory.app.sync

import androidx.room.withTransaction
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.KEY_INVENTORY_ID
import com.inventory.app.data.KEY_SYNC_VERSION
import com.inventory.app.data.SyncMetaEntity
import java.util.UUID

data class PhoneState(val inventoryId: String, val version: Long)

/** Reads what the mirror needs. The identity and the rows come from one transaction, so a restore cannot mix two inventories. */
class SyncSource(private val db: InventoryDatabase) {
    suspend fun state(): PhoneState = db.withTransaction {
        val dao = db.syncMetaDao()
        val id = dao.getValue(KEY_INVENTORY_ID) ?: UUID.randomUUID().toString().also { dao.put(SyncMetaEntity(KEY_INVENTORY_ID, it)) }
        PhoneState(id, dao.getValue(KEY_SYNC_VERSION)?.toLongOrNull() ?: 0L)
    }

    /** All rows newer than [base], including deleted ones. Zero means everything. */
    suspend fun changesSince(base: Long): MirrorDelta = db.withTransaction {
        val state = state()
        val after = if (base == 0L) -1L else base
        val items = db.itemDao().listUpdatedSince(after, Int.MAX_VALUE, 0)
        val labels = items.map { it.id }.chunked(500).flatMap { db.itemDao().listItemLabelsForItems(it) }.groupBy({ it.itemId }, { it.labelId })
        MirrorDelta(
            inventoryId = state.inventoryId,
            baseVersion = base,
            version = state.version,
            locations = db.locationDao().listUpdatedSince(after),
            labels = db.labelDao().listUpdatedSince(after),
            items = items.map { it.toMirrorItem(labels[it.id].orEmpty()) },
            attachments = db.attachmentDao().listUpdatedSince(after),
        )
    }
}
