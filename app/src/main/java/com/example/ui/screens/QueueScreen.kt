package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.DownloadStatus
import com.example.ui.components.EmptyMediaState
import com.example.ui.components.MediaTaskCard
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder

private enum class QueueFilter { ALL, ACTIVE, WAITING, ISSUES }

@Composable
fun QueueScreen(
    tasks: List<DownloadTaskEntity>,
    onCancelTask: (Long) -> Unit,
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onRetryTask: (Long) -> Unit,
    onDeleteTask: (Long) -> Unit,
    onOpenTask: (DownloadTaskEntity) -> Unit,
    onShareTask: (DownloadTaskEntity) -> Unit,
    liveProgressInfo: Map<Long, String> = emptyMap()
) {
    var selectedFilter by remember { mutableStateOf(QueueFilter.ALL) }

    val queueTasks = remember(tasks, selectedFilter) {
        val nonCompleted = tasks.filter { it.parsedStatus != DownloadStatus.COMPLETED }
        when (selectedFilter) {
            QueueFilter.ALL -> nonCompleted
            QueueFilter.ACTIVE -> nonCompleted.filter {
                it.parsedStatus == DownloadStatus.ANALYZING ||
                    it.parsedStatus == DownloadStatus.DOWNLOADING ||
                    it.parsedStatus == DownloadStatus.CONVERTING
            }
            QueueFilter.WAITING -> nonCompleted.filter {
                it.parsedStatus == DownloadStatus.QUEUED || it.parsedStatus == DownloadStatus.PAUSED
            }
            QueueFilter.ISSUES -> nonCompleted.filter {
                it.parsedStatus == DownloadStatus.FAILED ||
                    it.parsedStatus == DownloadStatus.MEMBERS_ONLY ||
                    it.parsedStatus == DownloadStatus.CANCELLED
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("queue_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.queue_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QueueFilterChip(
                    selected = selectedFilter == QueueFilter.ALL,
                    label = stringResource(R.string.queue_filter_all),
                    onClick = { selectedFilter = QueueFilter.ALL }
                )
                QueueFilterChip(
                    selected = selectedFilter == QueueFilter.ACTIVE,
                    label = stringResource(R.string.queue_filter_active),
                    onClick = { selectedFilter = QueueFilter.ACTIVE }
                )
                QueueFilterChip(
                    selected = selectedFilter == QueueFilter.WAITING,
                    label = stringResource(R.string.queue_filter_paused),
                    onClick = { selectedFilter = QueueFilter.WAITING }
                )
                QueueFilterChip(
                    selected = selectedFilter == QueueFilter.ISSUES,
                    label = stringResource(R.string.queue_filter_issues),
                    onClick = { selectedFilter = QueueFilter.ISSUES }
                )
            }
        }

        if (queueTasks.isEmpty()) {
            EmptyMediaState(
                title = stringResource(R.string.empty_queue_title),
                description = stringResource(R.string.empty_queue_desc)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(queueTasks, key = { it.id }) { task ->
                    MediaTaskCard(
                        task = task,
                        isLibraryMode = false,
                        onCancel = { onCancelTask(task.id) },
                        onPause = { onPauseTask(task.id) },
                        onResume = { onResumeTask(task.id) },
                        onRetry = { onRetryTask(task.id) },
                        onDelete = { onDeleteTask(task.id) },
                        onOpen = { onOpenTask(task) },
                        onShare = { onShareTask(task) },
                        liveStatusText = liveProgressInfo[task.id]
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = CrimsonCore,
            selectedLabelColor = Color.White,
            containerColor = ElevatedSlate,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = HairlineBorder,
            selectedBorderColor = CrimsonCore
        )
    )
}
