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
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.ui.components.EmptyMediaState
import com.example.ui.components.MediaTaskCard
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder

private enum class LibraryFilter { ALL, VIDEO, AUDIO }

@Composable
fun LibraryScreen(
    tasks: List<DownloadTaskEntity>,
    tempCacheBytes: Long = 0L,
    onClearTempCache: () -> Unit = {},
    onDeleteTask: (Long) -> Unit,
    onOpenTask: (DownloadTaskEntity) -> Unit,
    onShareTask: (DownloadTaskEntity) -> Unit
) {
    var selectedFilter by remember { mutableStateOf(LibraryFilter.ALL) }

    val completedTasks = remember(tasks, selectedFilter) {
        val completed = tasks.filter { it.parsedStatus == DownloadStatus.COMPLETED }
        when (selectedFilter) {
            LibraryFilter.ALL -> completed
            LibraryFilter.VIDEO -> completed.filter { it.parsedFormat == DownloadFormat.VIDEO_HD }
            LibraryFilter.AUDIO -> completed.filter { it.parsedFormat.isAudio }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("library_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.library_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )

                if (tempCacheBytes > 1024L * 1024L) {
                    val mbLabel = String.format(java.util.Locale.US, "%.1f MB", tempCacheBytes / (1024.0 * 1024.0))
                    androidx.compose.material3.Surface(
                        color = ElevatedSlate,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, HairlineBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.library_cache_label, mbLabel),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            androidx.compose.material3.TextButton(
                                onClick = onClearTempCache,
                                modifier = Modifier.testTag("library_clear_cache_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.library_clear_cache),
                                    color = CrimsonCore,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LibraryFilterChip(
                    selected = selectedFilter == LibraryFilter.ALL,
                    label = stringResource(R.string.library_filter_all),
                    onClick = { selectedFilter = LibraryFilter.ALL }
                )
                LibraryFilterChip(
                    selected = selectedFilter == LibraryFilter.VIDEO,
                    label = stringResource(R.string.library_filter_video),
                    onClick = { selectedFilter = LibraryFilter.VIDEO }
                )
                LibraryFilterChip(
                    selected = selectedFilter == LibraryFilter.AUDIO,
                    label = stringResource(R.string.library_filter_audio),
                    onClick = { selectedFilter = LibraryFilter.AUDIO }
                )
            }
        }

        if (completedTasks.isEmpty()) {
            EmptyMediaState(
                title = stringResource(R.string.empty_library_title),
                description = stringResource(R.string.empty_library_desc)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(completedTasks, key = { it.id }) { task ->
                    MediaTaskCard(
                        task = task,
                        isLibraryMode = true,
                        onCancel = {},
                        onPause = {},
                        onResume = {},
                        onRetry = {},
                        onDelete = { onDeleteTask(task.id) },
                        onOpen = { onOpenTask(task) },
                        onShare = { onShareTask(task) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryFilterChip(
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
