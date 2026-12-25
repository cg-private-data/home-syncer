package com.homesyncer.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey val url: String,
    @ColumnInfo(name = "is_active") val isActive: Boolean,
    @ColumnInfo(name = "added_at") val addedAt: Long
)

@Entity(tableName = "server_states")
data class ServerStateEntity(
    @PrimaryKey val serverUrl: String,
    val deviceId: Long? = null,
    val deviceName: String = "",
    val revoked: Boolean = false,
    val paused: Boolean = false,
    val rulePhoto: Boolean = true,
    val ruleVideo: Boolean = true,
    val ruleAudio: Boolean = true,
    val lastSyncAt: Long? = null,
    val lastCheckinAt: Long? = null,
    val lastError: String? = null
)

@Entity(
    tableName = "pending_uploads",
    indices = [Index(value = ["serverUrl", "mediaStoreId"], unique = true)]
)
data class PendingUploadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val serverUrl: String,
    val mediaStoreId: Long,
    val mediaType: String,
    val originalPath: String,
    val displayName: String,
    val mimeType: String? = null,
    val size: Long,
    val dateModified: Long,
    val hash: String = "",
    val uploadId: String = "",
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    val totalChunks: Int = 0,
    val nextChunk: Int = 0,
    val attempts: Int = 0,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE = 1024 * 1024
    }
}

@Entity(tableName = "synced_media", primaryKeys = ["serverUrl", "mediaStoreId"])
data class SyncedMediaEntity(
    val serverUrl: String,
    val mediaStoreId: Long,
    val mediaType: String,
    val originalPath: String,
    val displayName: String,
    val mimeType: String?,
    val size: Long,
    val dateModified: Long,
    val hash: String,
    val syncedAt: Long
)

data class TypeCount(
    val mediaType: String,
    val count: Int
)

@Dao
abstract class ServerDao {
    @Query("SELECT * FROM servers ORDER BY added_at ASC")
    abstract fun observeAll(): Flow<List<ServerEntity>>

    @Query("SELECT * FROM servers ORDER BY added_at ASC")
    abstract suspend fun getAll(): List<ServerEntity>

    @Query("SELECT * FROM servers WHERE is_active = 1 LIMIT 1")
    abstract suspend fun getActive(): ServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insert(server: ServerEntity)

    @Query("UPDATE servers SET is_active = 0")
    abstract suspend fun deactivateAll()

    @Query("UPDATE servers SET is_active = 1 WHERE url = :url")
    abstract suspend fun activate(url: String)

    @Transaction
    open suspend fun setActive(url: String) {
        deactivateAll()
        activate(url)
    }

    @Transaction
    open suspend fun addAndActivate(server: ServerEntity) {
        insert(server)
        setActive(server.url)
    }

    @Query("SELECT COUNT(*) FROM servers")
    abstract suspend fun count(): Int
}

@Dao
abstract class ServerStateDao {
    @Query("SELECT * FROM server_states WHERE serverUrl = :serverUrl")
    abstract fun observe(serverUrl: String): Flow<ServerStateEntity?>

    @Query("SELECT * FROM server_states WHERE serverUrl = :serverUrl")
    abstract suspend fun get(serverUrl: String): ServerStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(state: ServerStateEntity)
}

@Dao
abstract class PendingUploadDao {
    @Query("SELECT * FROM pending_uploads WHERE serverUrl = :serverUrl ORDER BY id ASC")
    abstract suspend fun listForServer(serverUrl: String): List<PendingUploadEntity>

    @Query("SELECT * FROM pending_uploads WHERE serverUrl = :serverUrl AND mediaStoreId = :mediaStoreId LIMIT 1")
    abstract suspend fun findByMedia(serverUrl: String, mediaStoreId: Long): PendingUploadEntity?

    @Query("SELECT * FROM pending_uploads WHERE id = :id")
    abstract suspend fun getById(id: Long): PendingUploadEntity?

    @Insert
    abstract suspend fun insert(item: PendingUploadEntity): Long

    @Update
    abstract suspend fun update(item: PendingUploadEntity)

    @Delete
    abstract suspend fun delete(item: PendingUploadEntity)

    @Query("DELETE FROM pending_uploads WHERE serverUrl = :serverUrl AND mediaStoreId = :mediaStoreId")
    abstract suspend fun deleteByMedia(serverUrl: String, mediaStoreId: Long)

    @Query("DELETE FROM pending_uploads WHERE serverUrl = :serverUrl")
    abstract suspend fun deleteByServer(serverUrl: String)

    @Query("SELECT * FROM pending_uploads WHERE serverUrl = :serverUrl")
    abstract fun observeList(serverUrl: String): Flow<List<PendingUploadEntity>>

    @Query("SELECT COUNT(*) FROM pending_uploads WHERE serverUrl = :serverUrl")
    abstract fun observeCount(serverUrl: String): Flow<Int>
}

@Dao
abstract class SyncedMediaDao {
    @Query("SELECT * FROM synced_media WHERE serverUrl = :serverUrl AND mediaStoreId = :mediaStoreId")
    abstract suspend fun get(serverUrl: String, mediaStoreId: Long): SyncedMediaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: SyncedMediaEntity)

    @Query("DELETE FROM synced_media WHERE serverUrl = :serverUrl")
    abstract suspend fun deleteByServer(serverUrl: String)

    @Query(
        "SELECT mediaType AS mediaType, COUNT(*) AS count FROM synced_media " +
            "WHERE serverUrl = :serverUrl GROUP BY mediaType"
    )
    abstract fun observeCounts(serverUrl: String): Flow<List<TypeCount>>
}

@Database(
    entities = [
        ServerEntity::class,
        ServerStateEntity::class,
        PendingUploadEntity::class,
        SyncedMediaEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun serverStateDao(): ServerStateDao
    abstract fun pendingUploadDao(): PendingUploadDao
    abstract fun syncedMediaDao(): SyncedMediaDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "home_syncer.db"
                ).build().also { INSTANCE = it }
            }
    }
}
