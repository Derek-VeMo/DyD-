package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.data.model.AudioCodecPreference
import com.example.data.model.Availability
import com.example.data.model.DownloadConfig
import com.example.data.model.DownloadFormat
import com.example.data.model.LiveCaptureMode
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.CrimsonOnContainer
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.StatusWarning
import com.example.ui.theme.StatusWarningContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadConfigSheet(
    mediaInfo: MediaInfo,
    config: DownloadConfig,
    onConfigChange: ((DownloadConfig) -> DownloadConfig) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isMembersOnly = mediaInfo.availability == Availability.MEMBERS_ONLY
    val isPlaylist = mediaInfo.kind == MediaKind.PLAYLIST && mediaInfo.playlistEntries.isNotEmpty()
    val isLive = mediaInfo.kind == MediaKind.LIVE
    val hasVideoFormats = mediaInfo.availableResolutions.isNotEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Preview card
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = ElevatedSlate,
                border = BorderStroke(1.dp, HairlineBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(116.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(8.dp))
                    ) {
                        val previewPainter = if (LocalInspectionMode.current) {
                            painterResource(R.drawable.img_hero_studio)
                        } else {
                            null
                        }
                        AsyncImage(
                            model = mediaInfo.thumbnailUrl ?: R.drawable.img_hero_studio,
                            contentDescription = mediaInfo.title,
                            placeholder = previewPainter,
                            error = previewPainter,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.22f))
                        )
                        if (isLive) {
                            Surface(
                                color = CrimsonCore,
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color.White)
                                    )
                                    Text(
                                        text = stringResource(R.string.sheet_live_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White
                                    )
                                }
                            }
                        } else {
                            Surface(
                                color = Color.Black.copy(alpha = 0.78f),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(4.dp)
                            ) {
                                Text(
                                    text = mediaInfo.durationLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = mediaInfo.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = mediaInfo.channel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (mediaInfo.usedNativeEngine && !isMembersOnly) {
                            Surface(
                                color = Color(0xFF17261E),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sheet_instant_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF56C285),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (isMembersOnly) {
                            Surface(
                                color = StatusWarningContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = StatusWarning,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.sheet_members_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StatusWarning
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isMembersOnly) {
                Surface(
                    color = StatusWarningContainer,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, StatusWarning.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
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
                            text = mediaInfo.membersOnlyReason ?: stringResource(R.string.sheet_members_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else if (mediaInfo.isPreviewOnly) {
                Surface(
                    color = ElevatedSlate,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, HairlineBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = StatusWarning,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.sheet_preview_only_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Format toggle
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = config.format == DownloadFormat.VIDEO_HD,
                    onClick = { onConfigChange { it.copy(format = DownloadFormat.VIDEO_HD) } },
                    enabled = hasVideoFormats,
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = CrimsonContainer,
                        activeContentColor = CrimsonOnContainer,
                        inactiveContainerColor = ElevatedSlate,
                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.testTag("sheet_mode_video_btn")
                ) {
                    Text(stringResource(R.string.sheet_mode_video))
                }
                SegmentedButton(
                    selected = config.format.isAudio,
                    onClick = {
                        val audioFmt = if (config.audioPreference == AudioCodecPreference.M4A) {
                            DownloadFormat.AUDIO_M4A
                        } else {
                            DownloadFormat.AUDIO_MP3
                        }
                        onConfigChange { it.copy(format = audioFmt) }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = CrimsonContainer,
                        activeContentColor = CrimsonOnContainer,
                        inactiveContainerColor = ElevatedSlate,
                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Audiotrack,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.testTag("sheet_mode_audio_btn")
                ) {
                    Text(stringResource(R.string.sheet_mode_audio))
                }
            }

            // Resolution OR MP3 bitrate selector
            if (config.format == DownloadFormat.VIDEO_HD) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.sheet_resolution),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        mediaInfo.availableResolutions.forEach { res ->
                            val selected = config.resolution == res
                            val estBytes = mediaInfo.estimatedSizesByResolution[res] ?: 0L
                            val labelText = if (estBytes > 0L) {
                                "$res • ${formatApproxSize(estBytes)}"
                            } else {
                                res
                            }
                            FilterChip(
                                selected = selected,
                                onClick = { onConfigChange { it.copy(resolution = res) } },
                                label = {
                                    Text(
                                        text = labelText,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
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
                                ),
                                modifier = Modifier.testTag("res_chip_$res")
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.sheet_video_mux_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.sheet_audio_codec),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            AudioCodecPreference.M4A to R.string.sheet_audio_m4a_chip,
                            AudioCodecPreference.MP3 to R.string.sheet_audio_mp3_chip
                        ).forEach { (codec, labelRes) ->
                            val selected = config.audioPreference == codec
                            val m4aSuffix = if (codec == AudioCodecPreference.M4A && mediaInfo.estimatedM4aBytes > 0L) {
                                " • ${formatApproxSize(mediaInfo.estimatedM4aBytes)}"
                            } else {
                                ""
                            }
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val fmt = if (codec == AudioCodecPreference.M4A) {
                                        DownloadFormat.AUDIO_M4A
                                    } else {
                                        DownloadFormat.AUDIO_MP3
                                    }
                                    onConfigChange {
                                        it.copy(format = fmt, audioPreference = codec)
                                    }
                                },
                                label = {
                                    Text(
                                        text = stringResource(labelRes) + m4aSuffix,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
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
                                ),
                                modifier = Modifier.testTag("audio_codec_${codec.extension}")
                            )
                        }
                    }
                    if (config.audioPreference == AudioCodecPreference.M4A) {
                        Text(
                            text = stringResource(R.string.sheet_audio_m4a_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.sheet_bitrate),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            mediaInfo.availableBitrates.forEach { kbps ->
                                val selected = config.audioBitrateKbps == kbps
                                val mp3Bytes = mediaInfo.estimatedMp3BytesByBitrate[kbps] ?: 0L
                                val bitrateLabel = if (mp3Bytes > 0L) {
                                    "$kbps kbps • ${formatApproxSize(mp3Bytes)}"
                                } else {
                                    "$kbps kbps"
                                }
                                FilterChip(
                                    selected = selected,
                                    onClick = { onConfigChange { it.copy(audioBitrateKbps = kbps) } },
                                    label = {
                                        Text(
                                            text = bitrateLabel,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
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
                                    ),
                                    modifier = Modifier.testTag("bitrate_chip_$kbps")
                                )
                            }
                        }
                    }
                }
            }

            // Live stream mode
            if (isLive) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RadioButtonChecked,
                            contentDescription = null,
                            tint = CrimsonCore,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.sheet_live_mode),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = config.liveCaptureMode == LiveCaptureMode.FROM_START_DVR,
                            onClick = { onConfigChange { it.copy(liveCaptureMode = LiveCaptureMode.FROM_START_DVR) } },
                            label = { Text(stringResource(R.string.sheet_live_dvr)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonContainer,
                                selectedLabelColor = CrimsonOnContainer
                            )
                        )
                        FilterChip(
                            selected = config.liveCaptureMode == LiveCaptureMode.FROM_LIVE_EDGE,
                            onClick = { onConfigChange { it.copy(liveCaptureMode = LiveCaptureMode.FROM_LIVE_EDGE) } },
                            label = { Text(stringResource(R.string.sheet_live_edge)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonContainer,
                                selectedLabelColor = CrimsonOnContainer
                            )
                        )
                    }
                }
            }

            // Dubbed audio track selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Translate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.sheet_dubbed_audio),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    mediaInfo.audioTracks.forEach { track ->
                        val selected = config.audioTrackId == track.id
                        FilterChip(
                            selected = selected,
                            onClick = { onConfigChange { it.copy(audioTrackId = track.id) } },
                            label = { Text(track.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CrimsonContainer,
                                selectedLabelColor = CrimsonOnContainer,
                                containerColor = ElevatedSlate
                            )
                        )
                    }
                }
            }

            // Subtitles (only for video mode)
            AnimatedVisibility(visible = config.format == DownloadFormat.VIDEO_HD) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Subtitles,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.sheet_subtitles),
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        Switch(
                            checked = config.includeSubtitles,
                            onCheckedChange = { checked ->
                                onConfigChange { it.copy(includeSubtitles = checked) }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = CrimsonCore
                            ),
                            modifier = Modifier.testTag("sheet_subtitles_switch")
                        )
                    }

                    AnimatedVisibility(visible = config.includeSubtitles) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                mediaInfo.subtitles.forEach { sub ->
                                    val selected = config.subtitleLanguage == sub.languageCode
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            onConfigChange { it.copy(subtitleLanguage = sub.languageCode) }
                                        },
                                        label = { Text(sub.label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = CrimsonContainer,
                                            selectedLabelColor = CrimsonOnContainer,
                                            containerColor = ElevatedSlate
                                        )
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.sheet_subtitle_embed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Switch(
                                    checked = config.embedSubtitles,
                                    onCheckedChange = { checked ->
                                        onConfigChange { it.copy(embedSubtitles = checked) }
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = CrimsonCore
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // Playlist selector
            if (isPlaylist) {
                HorizontalDivider(color = HairlineBorder)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.sheet_playlist_header, mediaInfo.playlistEntries.size),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Row {
                            TextButton(
                                onClick = {
                                    val publicIds = mediaInfo.playlistEntries
                                        .filter { it.availability == Availability.PUBLIC }
                                        .map { it.id }
                                        .toSet()
                                    onConfigChange { it.copy(selectedPlaylistIds = publicIds) }
                                }
                            ) {
                                Text(stringResource(R.string.sheet_select_all), color = CrimsonCore)
                            }
                            TextButton(
                                onClick = {
                                    val publicIds = mediaInfo.playlistEntries
                                        .filter { it.availability == Availability.PUBLIC }
                                        .map { it.id }
                                        .toSet()
                                    onConfigChange { curr ->
                                        curr.copy(selectedPlaylistIds = publicIds - curr.selectedPlaylistIds)
                                    }
                                }
                            ) {
                                Text(stringResource(R.string.sheet_invert), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        mediaInfo.playlistEntries.forEach { entry ->
                            val locked = entry.availability == Availability.MEMBERS_ONLY
                            val checked = !locked && entry.id in config.selectedPlaylistIds
                            Surface(
                                color = ElevatedSlate,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !locked) {
                                        onConfigChange { curr ->
                                            val next = if (checked) {
                                                curr.selectedPlaylistIds - entry.id
                                            } else {
                                                curr.selectedPlaylistIds + entry.id
                                            }
                                            curr.copy(selectedPlaylistIds = next)
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (locked) {
                                        Box(
                                            modifier = Modifier.size(48.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Lock,
                                                contentDescription = stringResource(R.string.sheet_members_badge),
                                                tint = StatusWarning,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { isChecked ->
                                                onConfigChange { curr ->
                                                    val next = if (isChecked) {
                                                        curr.selectedPlaylistIds + entry.id
                                                    } else {
                                                        curr.selectedPlaylistIds - entry.id
                                                    }
                                                    curr.copy(selectedPlaylistIds = next)
                                                }
                                            },
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = CrimsonCore,
                                                checkmarkColor = Color.White
                                            )
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (locked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (locked) stringResource(R.string.sheet_members_badge) else "${entry.channel} • ${entry.durationLabel}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (locked) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val buttonLabel = when {
                isPlaylist -> stringResource(R.string.sheet_download_playlist_btn, config.selectedPlaylistIds.size)
                config.format == DownloadFormat.AUDIO_M4A -> stringResource(R.string.sheet_download_m4a_btn)
                config.format == DownloadFormat.AUDIO_MP3 -> stringResource(R.string.sheet_download_mp3_btn, config.audioBitrateKbps)
                else -> stringResource(R.string.sheet_download_btn)
            }

            Button(
                onClick = onSubmit,
                enabled = !isMembersOnly && (!isPlaylist || config.selectedPlaylistIds.isNotEmpty()),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("sheet_submit_download_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CrimsonCore,
                    contentColor = Color.White
                ),
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = buttonLabel,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

private fun formatApproxSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(java.util.Locale.US, "~%.2f GB", mb / 1024.0)
    } else if (mb >= 1.0) {
        String.format(java.util.Locale.US, "~%.1f MB", mb)
    } else {
        val kb = (bytes / 1024.0).coerceAtLeast(1.0)
        String.format(java.util.Locale.US, "~%.0f KB", kb)
    }
}
