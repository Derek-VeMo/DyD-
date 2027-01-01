package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadTaskEntity?

    @Query(
        "SELECT id FROM download_tasks WHERE status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun getActiveTaskIds(): List<Long>

    @Query(
        "SELECT id FROM download_tasks WHERE status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING', 'PAUSED')"
    )
    suspend fun getActiveOrPausedTaskIds(): List<Long>

    @Query(
        "SELECT * FROM download_tasks WHERE status = 'QUEUED' AND id != :excludeTaskId ORDER BY createdAt ASC LIMIT :limit"
    )
    suspend fun getQueuedTasks(excludeTaskId: Long, limit: Int): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tasks: List<DownloadTaskEntity>): List<Long>

    @Update
    suspend fun update(task: DownloadTaskEntity)

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun updateState(
        id: Long,
        status: String,
        progress: Int,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = :status, progress = MAX(progress, :progress), progressText = :progressText, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun updateProgressIfActive(
        id: Long,
        status: String,
        progress: Int,
        progressText: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = :status, progress = 100, qualityLabel = :qualityLabel, localUri = :localUri, mimeType = :mimeType, fileName = :fileName, sizeBytes = :sizeBytes, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun markCompleted(
        id: Long,
        status: String,
        qualityLabel: String,
        localUri: String,
        mimeType: String,
        fileName: String,
        sizeBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = :status, progress = 100, progressText = NULL, localUri = :localUri, mimeType = :mimeType, fileName = :fileName, sizeBytes = :sizeBytes, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun markCompletedIfActive(
        id: Long,
        status: String,
        localUri: String,
        mimeType: String,
        fileName: String,
        sizeBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, progressText = :progressText, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun updateStateIfActive(
        id: Long,
        status: String,
        progress: Int,
        errorMessage: String? = null,
        progressText: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'ANALYZING', progress = 0, progressText = :progressText, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun resetProgressForAttempt(
        id: Long,
        progressText: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET remoteJobId = :jobId, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateRemoteJobId(
        id: Long,
        jobId: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'CANCELLED', progress = 0, progressText = NULL, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING', 'PAUSED')"
    )
    suspend fun updateCancelledIfActive(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'PAUSED', progressText = 'Descarga pausada', updatedAt = :updatedAt WHERE id = :id AND status IN ('QUEUED', 'ANALYZING', 'DOWNLOADING', 'CONVERTING')"
    )
    suspend fun updatePausedIfActive(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        "UPDATE download_tasks SET status = 'QUEUED', progressText = 'Reanudando descarga…', errorMessage = NULL, updatedAt = :updatedAt WHERE id = :id AND status = 'PAUSED'"
    )
    suspend fun resumePaused(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query(
        "UPDATE download_tasks SET status = 'QUEUED', progress = 0, progressText = NULL, errorMessage = NULL, localUri = NULL, mimeType = NULL, fileName = NULL, sizeBytes = 0, updatedAt = :updatedAt WHERE id = :id AND status IN ('CANCELLED', 'FAILED')"
    )
    suspend fun resetForRetry(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()
}
