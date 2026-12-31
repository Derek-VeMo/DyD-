package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaKind
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.CrimsonOnContainer
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusErrorContainer
import com.example.ui.theme.StatusSuccess
import com.example.ui.theme.StatusSuccessContainer
import com.example.ui.theme.StatusWarning
import com.example.ui.theme.StatusWarningContainer
import java.util.Locale

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", kb)
    }
}

@Composable
fun StatusPill(
    status: DownloadStatus,
    modifier: Modifier = Modifier
) {
    val (labelRes, bg, fg) = when (status) {
        DownloadStatus.QUEUED -> Triple(R.string.status_queued, ElevatedSlate, MaterialTheme.colorScheme.onSurfaceVariant)
        DownloadStatus.ANALYZING -> Triple(R.string.status_analyzing, CrimsonContainer, CrimsonOnContainer)
        DownloadStatus.DOWNLOADING -> Triple(R.string.status_downloading, CrimsonContainer, CrimsonOnContainer)
        DownloadStatus.CONVERTING -> Triple(R.string.status_converting, CrimsonContainer, CrimsonOnContainer)
        DownloadStatus.COMPLETED -> Triple(R.string.status_completed, StatusSuccessContainer, StatusSuccess)
        DownloadStatus.FAILED -> Triple(R.string.status_failed, StatusErrorContainer, StatusError)
        DownloadStatus.MEMBERS_ONLY -> Triple(R.string.status_members_only, StatusWarningContainer, StatusWarning)
        DownloadStatus.CANCELLED -> Triple(R.string.status_cancelled, ElevatedSlate, MaterialTheme.colorScheme.onSurfaceVariant)
        DownloadStatus.PAUSED -> Triple(R.string.status_paused, ElevatedSlate, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (status == DownloadStatus.MEMBERS_ONLY) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(12.dp)
                )
            } else if (status == DownloadStatus.FAILED) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1
            )
        }
    }
}

@Composable
fun MediaTaskCard(
    task: DownloadTaskEntity,
    isLibraryMode: Boolean,
    onCancel: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    liveStatusText: String? = null
) {
    val status = task.parsedStatus
    val isAudio = task.parsedFormat.isAudio
    val isActive = status == DownloadStatus.QUEUED ||
        status == DownloadStatus.ANALYZING ||
        status == DownloadStatus.DOWNLOADING ||
        status == DownloadStatus.CONVERTING
    val isPaused = status == DownloadStatus.PAUSED

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("task_card_${task.id}"),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, HairlineBorder)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ElevatedSlate)
                ) {
                    val previewPainter = if (LocalInspectionMode.current) {
                        painterResource(R.drawable.img_empty_media)
                    } else {
                        null
                    }
                    AsyncImage(
                        model = task.thumbnailUrl ?: R.drawable.img_empty_media,
                        contentDescription = task.title,
                        placeholder = previewPainter,
                        error = previewPainter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.25f))
                    )
                    Surface(
                        color = if (isAudio) CrimsonCore else Color.Black.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = if (isAudio) Icons.Rounded.Audiotrack else Icons.Rounded.Videocam,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(10.dp)
                            )
                            Text(
                                text = task.qualityLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val displayTitle = if (task.title.startsWith("Audio rápido") && !task.fileName.isNullOrBlank()) {
                        task.fileName.substringBeforeLast('.').ifBlank { task.title }
                    } else {
                        task.title
                    }
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(task.channel)
                            if (task.parsedMediaKind == MediaKind.LIVE) append(" • EN VIVO")
                            if (task.parsedMediaKind == MediaKind.PLAYLIST) append(" • LISTA")
                            val formattedSize = formatFileSize(task.sizeBytes)
                            if (formattedSize.isNotBlank()) append(" • $formattedSize")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPill(status = status)
                        val liveHint = liveStatusText?.takeIf { it.isNotBlank() } ?: task.progressText.orEmpty()
                        val routeBadge = when {
                            !isActive -> null
                            liveHint.startsWith("Uniendo MP4", ignoreCase = true) -> "Uniendo MP4" to StatusSuccess
                            liveHint.startsWith("Rápido nativo", ignoreCase = true) -> "Rápido nativo" to StatusSuccess
                            liveHint.startsWith("Respaldo yt-dlp", ignoreCase = true) -> "Respaldo yt-dlp" to StatusWarning
                            else -> null
                        }
                        if (routeBadge != null) {
                            Surface(
                                color = ElevatedSlate,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = routeBadge.first,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = routeBadge.second,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                        if (!task.subtitleLanguage.isNullOrBlank()) {
                            Surface(
                                color = ElevatedSlate,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "SUB ${task.subtitleLanguage.uppercase()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (isActive) {
                Spacer(modifier = Modifier.height(10.dp))
                val displayHint = liveStatusText?.takeIf { it.isNotBlank() } ?: task.progressText
                when (status) {
                    DownloadStatus.QUEUED -> Text(
                        text = displayHint ?: stringResource(R.string.download_queued_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    DownloadStatus.ANALYZING, DownloadStatus.CONVERTING -> {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = CrimsonCore,
                                trackColor = ElevatedSlate
                            )
                            Text(
                                text = displayHint ?: stringResource(
                                    if (status == DownloadStatus.ANALYZING) {
                                        R.string.download_preparing_hint
                                    } else {
                                        R.string.download_converting_hint
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    DownloadStatus.DOWNLOADING -> {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { task.progress.coerceIn(0, 100) / 100f },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    color = CrimsonCore,
                                    trackColor = ElevatedSlate
                                )
                                Text(
                                    text = "${task.progress.coerceIn(0, 100)}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (!displayHint.isNullOrBlank()) {
                                Text(
                                    text = displayHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }
            if (isPaused) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.download_paused_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!task.errorMessage.isNullOrBlank() &&
                (status == DownloadStatus.FAILED || status == DownloadStatus.MEMBERS_ONLY)
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = task.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status == DownloadStatus.MEMBERS_ONLY) StatusWarning else StatusError,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isLibraryMode && status == DownloadStatus.COMPLETED && !task.localUri.isNullOrBlank()) {
                    IconButton(
                        onClick = onOpen,
                        modifier = Modifier.testTag("open_task_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = stringResource(R.string.action_open),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onShare,
                        modifier = Modifier.testTag("share_task_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.action_share),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (isActive) {
                    IconButton(
                        onClick = onPause,
                        modifier = Modifier.testTag("pause_task_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = stringResource(R.string.action_pause),
                            tint = CrimsonCore,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (isActive || isPaused) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("cancel_task_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (isPaused) {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier.testTag("resume_task_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(R.string.action_resume),
                                tint = CrimsonCore,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                if (status == DownloadStatus.FAILED || status == DownloadStatus.CANCELLED) {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag("retry_task_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.action_retry),
                            tint = CrimsonCore,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_task_${task.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun EmptyMediaState(
    title: String,
    description: String,
    modifier: Modifier = Modifier
) {
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_empty_media)
    } else {
        null
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AsyncImage(
            model = R.drawable.img_empty_media,
            contentDescription = title,
            placeholder = previewPainter,
            error = previewPainter,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(192.dp)
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(16.dp))
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
