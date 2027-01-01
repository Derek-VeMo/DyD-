package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.EngineStatus
import com.example.data.model.PrefetchState
import com.example.ui.components.EmptyMediaState
import com.example.ui.components.MediaTaskCard
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusSuccess

@Composable
fun HomeScreen(
    urlInput: String,
    isAnalyzing: Boolean,
    engineStatus: EngineStatus,
    recentTasks: List<DownloadTaskEntity>,
    onUrlChange: (String) -> Unit,
    onAnalyzeClick: () -> Unit,
    onOpenQuickMp3: () -> Unit,
    onOpenExplore: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenQueue: () -> Unit,
    onCancelTask: (Long) -> Unit,
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onRetryTask: (Long) -> Unit,
    onDeleteTask: (Long) -> Unit,
    onOpenTask: (DownloadTaskEntity) -> Unit,
    onShareTask: (DownloadTaskEntity) -> Unit,
    liveProgressInfo: Map<Long, String> = emptyMap(),
    prefetchState: PrefetchState = PrefetchState.Idle
) {
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_screen"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Brand and engine status
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )

                val statusText = when (engineStatus) {
                    is EngineStatus.Ready -> "Motor listo"
                    EngineStatus.Initializing -> "Iniciando…"
                    is EngineStatus.Error -> "Revisar motor"
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { onOpenSettings() }
                        .testTag("engine_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.home_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = stringResource(R.string.home_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Link input
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = onUrlChange,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.url_input_placeholder),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_url_input"),
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    clipboard.getText()?.text?.let { onUrlChange(it) }
                                },
                                modifier = Modifier.testTag("home_paste_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = stringResource(R.string.url_paste_action),
                                    tint = CrimsonCore,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onAnalyzeClick() }),
                        shape = MaterialTheme.shapes.medium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CrimsonCore,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    )

                    when (prefetchState) {
                        is PrefetchState.Loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.testTag("home_prefetch_loading")
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.8.dp,
                                    color = CrimsonCore
                                )
                                Text(
                                    text = stringResource(R.string.prefetch_loading),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        is PrefetchState.Ready -> {
                            val label = if (prefetchState.usedNativeEngine && prefetchState.latencyMs > 0L) {
                                stringResource(R.string.prefetch_ready_native_ms, prefetchState.latencyMs)
                            } else if (prefetchState.usedNativeEngine) {
                                stringResource(R.string.prefetch_ready_native)
                            } else {
                                stringResource(R.string.prefetch_ready_fallback)
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusSuccess,
                                modifier = Modifier.testTag("home_prefetch_ready")
                            )
                        }
                        is PrefetchState.Fallback -> {
                            Text(
                                text = stringResource(R.string.prefetch_fallback_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("home_prefetch_fallback")
                            )
                        }
                        PrefetchState.Idle -> Unit
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onAnalyzeClick,
                            enabled = !isAnalyzing && urlInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("home_analyze_btn"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrimsonCore,
                                contentColor = Color.White
                            ),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            if (isAnalyzing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.url_analyze_action),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        Button(
                            onClick = onOpenQuickMp3,
                            modifier = Modifier
                                .height(52.dp)
                                .testTag("home_quick_mp3_btn"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElevatedSlate,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            shape = MaterialTheme.shapes.medium,
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Audiotrack,
                                contentDescription = stringResource(R.string.quick_mp3_fab),
                                tint = CrimsonCore,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Audio", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Surface(
                        color = ElevatedSlate,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, com.example.ui.theme.HairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { onOpenExplore() }
                            .testTag("home_open_explore_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = CrimsonCore,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.home_open_browser),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "YouTube · TikTok · Reels",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        if (engineStatus is EngineStatus.Error) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, StatusError),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onOpenSettings() }
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = StatusError,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Motor local pendiente",
                                style = MaterialTheme.typography.titleSmall,
                                color = StatusError
                            )
                            Text(
                                text = engineStatus.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Recent Activity
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.section_recent),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (recentTasks.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onOpenQueue() }
                    ) {
                        Text(
                            text = stringResource(R.string.action_see_all),
                            color = CrimsonCore,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        if (recentTasks.isEmpty()) {
            item {
                EmptyMediaState(
                    title = stringResource(R.string.empty_home_title),
                    description = stringResource(R.string.empty_home_desc)
                )
            }
        } else {
            items(recentTasks.take(3), key = { it.id }) { task ->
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
