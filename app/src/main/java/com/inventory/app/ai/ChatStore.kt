package com.inventory.app.ai

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val MAX_CHAT_TITLE = 60

@Entity(tableName = "chat_threads")
data class ChatThread(@PrimaryKey val id: String, val title: String, val createdAt: Long, val updatedAt: Long)

/** An item that an answer names, as it was at that time. The item may be gone since. */
@Serializable
data class ChatLink(val ref: Int, val itemId: String, val name: String, val locationId: String? = null, val location: String? = null)

/** A finished answer. [sent] is what a cloud provider saw, and null for an answer written on the device. */
@Entity(
    tableName = "chat_turns",
    foreignKeys = [ForeignKey(ChatThread::class, ["id"], ["threadId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("threadId")],
)
data class ChatTurn(
    val threadId: String,
    val question: String,
    val answer: String,
    val providerName: String,
    val onDevice: Boolean,
    @Embedded(prefix = "sent_") val sent: SentTurn?,
    val links: List<ChatLink>,
    val createdAt: Long,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

class ChatConverters {
    @TypeConverter fun toJson(links: List<ChatLink>): String = Json.encodeToString(links)
    @TypeConverter fun fromJson(text: String): List<ChatLink> = Json.decodeFromString(text)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_threads ORDER BY updatedAt DESC, id")
    suspend fun threads(): List<ChatThread>

    @Query("SELECT * FROM chat_turns WHERE threadId = :threadId ORDER BY id")
    suspend fun turns(threadId: String): List<ChatTurn>

    /** Starts the thread when this is its first turn. */
    @Transaction
    suspend fun add(turn: ChatTurn) {
        insertThread(ChatThread(turn.threadId, chatTitle(turn.question), turn.createdAt, turn.createdAt))
        touch(turn.threadId, turn.createdAt)
        insertTurn(turn)
    }

    @Query("UPDATE chat_threads SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    @Query("DELETE FROM chat_threads WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM chat_threads")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertThread(thread: ChatThread)
    @Insert suspend fun insertTurn(turn: ChatTurn)
    @Query("UPDATE chat_threads SET updatedAt = :at WHERE id = :id") suspend fun touch(id: String, at: Long)
}

/** Kept apart from the inventory, so that no backup, restore or web sync can ever include a chat. */
@Database(entities = [ChatThread::class, ChatTurn::class], version = 1)
@TypeConverters(ChatConverters::class)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    companion object {
        fun build(context: Context): ChatDatabase =
            Room.databaseBuilder(context.applicationContext, ChatDatabase::class.java, "chats.db").build()
    }
}

/** One line, at most [MAX_CHAT_TITLE] characters. */
fun chatTitle(text: String): String {
    val line = text.trim().replace(Regex("\\s+"), " ")
    return if (line.length <= MAX_CHAT_TITLE) line else line.take(MAX_CHAT_TITLE - 1).trimEnd() + "…"
}
