package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.model.AppSettings
import com.example.data.model.AudioCodecPreference
import com.example.data.model.EngineStatus
import com.example.data.model.ExtractionRulesStatus
import com.example.data.model.MediaInfo
import com.example.data.model.RulesSource
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusSuccess
import com.example.ui.theme.StatusWarning

@Composable
fun SettingsScreen(
    settings: AppSettings,
    engineStatus: EngineStatus,
    rulesStatus: ExtractionRulesStatus = ExtractionRulesStatus(),
    isUpdatingEngine: Boolean,
    isUpdatingRules: Boolean = false,
    tempCacheBytes: Long = 0L,
    onClearTempCache: () -> Unit = {},
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onReinitEngine: () -> Unit,
    onUpdateEngine: () -> Unit,
    onRefreshRules: () -> Unit = {},
    onCheckUpdates: (String, String) -> Unit
) {
    var githubRepoDraft by remember(settings.githubRepo) { mutableStateOf(settings.githubRepo) }
    var githubTokenDraft by remember(settings.githubToken) { mutableStateOf(settings.githubToken) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        // Local Engine Card
        item {
            SettingsSectionCard(title = "Motor integrado (en tu teléfono)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (engineStatus) {
                            is EngineStatus.Ready -> {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = StatusSuccess,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "yt-dlp ${engineStatus.ytDlpVersion} + FFmpeg listo",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StatusSuccess
                                )
                            }
                            EngineStatus.Initializing -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = CrimsonCore
                                )
                                Text(
                                    text = "Inicializando motor local…",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StatusWarning
                                )
                            }
                            is EngineStatus.Error -> {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = StatusError,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Error al inicializar",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StatusError
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                        Button(
                            onClick = onUpdateEngine,
                            enabled = !isUpdatingEngine,
                            colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_update_engine_btn")
                        ) {
                            if (isUpdatingEngine) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Actualizando…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Actualizar yt-dlp", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        OutlinedButton(
                            onClick = onReinitEngine,
                            enabled = !isUpdatingEngine,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("settings_reinit_engine_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Recargar")
                        }
                    }

                if (engineStatus is EngineStatus.Error) {
                    Text(
                        text = engineStatus.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusError
                    )
                }

                val rulesSourceLabel = when (rulesStatus.source) {
                    RulesSource.REMOTE -> "Remoto GitHub"
                    RulesSource.CACHED -> "Caché local"
                    RulesSource.BUNDLED -> "Respaldo integrado"
                }
                Text(
                    text = "Reglas de extracción: v${rulesStatus.version} · ${rulesStatus.updatedAt} ($rulesSourceLabel)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = onRefreshRules,
                    enabled = !isUpdatingRules,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_refresh_rules_btn")
                ) {
                    if (isUpdatingRules) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = CrimsonCore
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Actualizando reglas…")
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Actualizar reglas remotas (JSON)")
                    }
                }

                Text(
                    text = "Motor híbrido activo: InnerTube nativo (ANDROID_VR → iOS → Android) + Range paralelo + MediaMuxer directo a Descargas/PulsoMedia, con respaldo automático yt-dlp/FFmpeg.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val cacheMbLabel = String.format(java.util.Locale.US, "%.1f MB", tempCacheBytes / (1024.0 * 1024.0))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Almacenamiento temporal",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Caché actual: $cacheMbLabel (se limpia automáticamente al terminar)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = onClearTempCache,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("settings_clear_cache_btn")
                    ) {
                        Text(stringResource(R.string.library_clear_cache))
                    }
                }
            }
        }

        // Defaults Card
        item {
            SettingsSectionCard(title = stringResource(R.string.settings_section_defaults)) {
                Text(
                    text = stringResource(R.string.settings_default_resolution),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaInfo.DEFAULT_RESOLUTIONS.forEach { res ->
                        val selected = settings.defaultResolution == res
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdateSettings { it.copy(defaultResolution = res) } },
                            label = { Text(res, style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonCore,
                                selectedLabelColor = Color.White,
                                containerColor = ElevatedSlate
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = CrimsonCore
                            ),
                            modifier = Modifier.testTag("default_res_$res")
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_default_audio_format),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        AudioCodecPreference.M4A to R.string.sheet_audio_m4a_chip,
                        AudioCodecPreference.MP3 to R.string.sheet_audio_mp3_chip
                    ).forEach { (codec, labelRes) ->
                        val selected = settings.defaultAudioFormat == codec
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdateSettings { it.copy(defaultAudioFormat = codec) } },
                            label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonCore,
                                selectedLabelColor = Color.White,
                                containerColor = ElevatedSlate
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = CrimsonCore
                            ),
                            modifier = Modifier.testTag("default_audio_${codec.extension}")
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_default_bitrate),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaInfo.DEFAULT_BITRATES.forEach { kbps ->
                        val selected = settings.defaultAudioBitrateKbps == kbps
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdateSettings { it.copy(defaultAudioBitrateKbps = kbps) } },
                            label = { Text("$kbps kbps", style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonCore,
                                selectedLabelColor = Color.White,
                                containerColor = ElevatedSlate
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = CrimsonCore
                            ),
                            modifier = Modifier.testTag("default_bitrate_$kbps")
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_parallel_downloads),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    (1..3).forEach { count ->
                        val selected = settings.maxConcurrentDownloads == count
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateSettings { it.copy(maxConcurrentDownloads = count) }
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.settings_parallel_downloads_option, count),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonCore,
                                selectedLabelColor = Color.White,
                                containerColor = ElevatedSlate
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = HairlineBorder,
                                selectedBorderColor = CrimsonCore
                            ),
                            modifier = Modifier.testTag("parallel_downloads_$count")
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.settings_parallel_downloads_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_default_subtitles),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = settings.defaultSubtitlesEnabled,
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(defaultSubtitlesEnabled = checked) }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = CrimsonCore
                        )
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_wifi_only),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = settings.wifiOnly,
                        onCheckedChange = { checked ->
                            onUpdateSettings { it.copy(wifiOnly = checked) }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = CrimsonCore
                        ),
                        modifier = Modifier.testTag("settings_wifi_only_switch")
                    )
                }
                Text(
                    text = stringResource(R.string.settings_wifi_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Updates Card
        item {
            SettingsSectionCard(title = stringResource(R.string.settings_section_updates)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_current_version),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_SHA})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                OutlinedTextField(
                    value = githubRepoDraft,
                    onValueChange = { githubRepoDraft = it },
                    label = { Text(stringResource(R.string.settings_github_repo)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_github_repo_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrimsonCore,
                        unfocusedBorderColor = HairlineBorder,
                        focusedContainerColor = ElevatedSlate,
                        unfocusedContainerColor = ElevatedSlate
                    )
                )

                OutlinedTextField(
                    value = githubTokenDraft,
                    onValueChange = { githubTokenDraft = it },
                    label = { Text(stringResource(R.string.settings_github_token)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_github_token_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrimsonCore,
                        unfocusedBorderColor = HairlineBorder,
                        focusedContainerColor = ElevatedSlate,
                        unfocusedContainerColor = ElevatedSlate
                    )
                )

                Text(
                    text = "Si tu repositorio es privado, GitHub devuelve HTTP 404 sin token. Hazlo público o usa un token con permiso Contents: Read.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    githubRepo = githubRepoDraft,
                                    githubToken = githubTokenDraft
                                )
                            }
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("settings_save_updater_btn")
                    ) {
                        Text(stringResource(R.string.action_save))
                    }

                    Button(
                        onClick = {
                            onCheckUpdates(githubRepoDraft, githubTokenDraft)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_check_updates_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_check_updates))
                    }
                }
            }
        }

        // Transparency Policy Card
        item {
            SettingsSectionCard(title = stringResource(R.string.settings_section_policy)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = StatusWarning,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_members_policy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}
