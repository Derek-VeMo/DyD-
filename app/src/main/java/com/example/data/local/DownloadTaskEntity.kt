package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaKind

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceUrl: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String?,
    val mediaKind: String = MediaKind.VIDEO.name,
    val format: String = DownloadFormat.VIDEO_HD.name,
    val qualityLabel: String,
    val subtitleLanguage: String? = null,
    val embedSubtitles: Boolean = true,
    val audioTrackLabel: String = "Audio original",
    val liveModeLabel: String? = null,
    val status: String = DownloadStatus.QUEUED.name,
    val progress: Int = 0,
    val progressText: String? = null,
    val sizeBytes: Long = 0L,
    val remoteJobId: String? = null,
    val localUri: String? = null,
    val mimeType: String? = null,
    val fileName: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val parsedStatus: DownloadStatus
        get() = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.QUEUED)

    val parsedFormat: DownloadFormat
        get() = runCatching { DownloadFormat.valueOf(format) }.getOrDefault(DownloadFormat.VIDEO_HD)

    val parsedMediaKind: MediaKind
        get() = runCatching { MediaKind.valueOf(mediaKind) }.getOrDefault(MediaKind.VIDEO)
}
