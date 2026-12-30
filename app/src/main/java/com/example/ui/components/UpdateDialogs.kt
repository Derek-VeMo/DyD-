package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.UpdateInfo
import com.example.data.model.UpdateState
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusSuccess
import com.example.ui.theme.StatusWarning

@Composable
fun UpdateDialogs(
    state: UpdateState,
    onStartDownload: (UpdateInfo) -> Unit,
    onOpenInstallPermission: () -> Unit,
    onSaveConflictApk: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRetryInstall: (String) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        UpdateState.Idle -> Unit

        UpdateState.Checking -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = MaterialTheme.colorScheme.surface,
                title = { Text("Buscando actualizaciones…") },
                text = {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = CrimsonCore,
                        trackColor = ElevatedSlate
                    )
                },
                confirmButton = {}
            )
        }

        is UpdateState.UpToDate -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = StatusSuccess,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text(stringResource(R.string.update_up_to_date)) },
                text = {
                    Text(
                        text = "Versión instalada: v${state.currentVersion}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White)
                    ) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            )
        }

        is UpdateState.Available -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = CrimsonCore,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text(stringResource(R.string.update_available_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "v${state.info.versionName} (${state.info.buildSha.ifBlank { "release" }})",
                            style = MaterialTheme.typography.labelMedium,
                            color = CrimsonCore
                        )
                        Text(
                            text = state.info.releaseNotes,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onStartDownload(state.info) },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                        modifier = Modifier.testTag("update_download_confirm_btn")
                    ) {
                        Text(stringResource(R.string.update_download_btn))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.update_later_btn), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }

        is UpdateState.Downloading -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = MaterialTheme.colorScheme.surface,
                title = { Text(stringResource(R.string.update_downloading)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.progress >= 0) {
                            LinearProgressIndicator(
                                progress = { state.progress / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = CrimsonCore,
                                trackColor = ElevatedSlate
                            )
                            Text(
                                text = "${state.progress}% • v${state.info.versionName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = CrimsonCore,
                                trackColor = ElevatedSlate
                            )
                            Text(
                                text = "Descargando… • v${state.info.versionName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {}
            )
        }

        UpdateState.Verifying -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = MaterialTheme.colorScheme.surface,
                title = { Text(stringResource(R.string.update_verifying)) },
                text = {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = CrimsonCore,
                        trackColor = ElevatedSlate
                    )
                },
                confirmButton = {}
            )
        }

        is UpdateState.AwaitingInstallPermission -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = StatusWarning,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text(stringResource(R.string.update_permission_title)) },
                text = { Text(stringResource(R.string.update_permission_desc)) },
                confirmButton = {
                    Button(
                        onClick = onOpenInstallPermission,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                        modifier = Modifier.testTag("update_open_permission_btn")
                    ) {
                        Text(stringResource(R.string.update_permission_btn))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }

        is UpdateState.SignatureConflict -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = StatusWarning,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text(stringResource(R.string.update_conflict_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.update_conflict_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.savedToDownloadsUri != null) {
                            Text(
                                text = stringResource(R.string.update_saved_ok),
                                style = MaterialTheme.typography.labelMedium,
                                color = StatusSuccess
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = onSaveConflictApk,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("update_save_conflict_apk_btn")
                        ) {
                            Text(stringResource(R.string.update_save_downloads))
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onOpenAppInfo,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                        modifier = Modifier.testTag("update_open_app_info_btn")
                    ) {
                        Text(stringResource(R.string.update_open_app_info))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }

        is UpdateState.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = StatusSuccess,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text("Actualización lista") },
                text = { Text("v${state.info.versionName} verificada correctamente.") },
                confirmButton = {
                    Button(
                        onClick = { onRetryInstall(state.apkPath) },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White)
                    ) {
                        Text("Instalar ahora")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }

        is UpdateState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = MaterialTheme.colorScheme.surface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = StatusError,
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = { Text("Error de actualización") },
                text = { Text(state.message) },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White)
                    ) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            )
        }
    }
}
