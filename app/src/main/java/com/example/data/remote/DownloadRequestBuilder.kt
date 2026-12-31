package com.example.data.remote

import com.example.data.local.DownloadTaskEntity
import com.example.data.model.DownloadFormat
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

internal data class DownloadStrategy(
    val extractorArgs: String?,
    val useQuickJs: Boolean,
    val allowUnconstrainedFormat: Boolean,
    val forceMp4Merge: Boolean = true,
    val allowAria2c: Boolean = true,
    val useCachedInfoJson: Boolean = false
)

internal object DownloadRequestBuilder {

    fun shouldUseAria2c(
        rules: ExtractionRules,
        hostOverride: HostRuleOverride?,
        aria2cAvailable: Boolean,
        isLiveTask: Boolean,
        hasFragmentedStreams: Boolean,
        hasProgressiveStreams: Boolean,
        forceDisabled: Boolean,
        strategyAllowsAria2c: Boolean
    ): Boolean {
        if (forceDisabled || !strategyAllowsAria2c || !aria2cAvailable || !rules.aria2cEnabled) return false
        if (isLiveTask) return false
        if (hostOverride?.disableAria2c == true) return false
        // Fragmented HLS/DASH streams perform better and more reliably on yt-dlp native concurrent fragments
        if (rules.hlsNativeDownloader && hasFragmentedStreams && !hasProgressiveStreams) return false
        if (rules.hlsNativeDownloader && hasFragmentedStreams) return false
        return true
    }

    fun buildStrategies(
        isYouTube: Boolean,
        rules: ExtractionRules,
        hostOverride: HostRuleOverride?,
        hasCachedInfo: Boolean
    ): List<DownloadStrategy> {
        val strategies = mutableListOf<DownloadStrategy>()
        if (hasCachedInfo) {
            strategies.add(
                DownloadStrategy(
                    extractorArgs = null,
                    useQuickJs = false,
                    allowUnconstrainedFormat = false,
                    forceMp4Merge = isYouTube,
                    allowAria2c = true,
                    useCachedInfoJson = true
                )
            )
        }

        if (isYouTube) {
            val hostArgs = hostOverride?.extractorArgs?.takeIf { it.isNotBlank() }
            val clients = rules.youtubeClients.ifEmpty { listOf("android,web", "ios,mweb") }
            if (hostArgs != null) {
                strategies.add(
                    DownloadStrategy(
                        extractorArgs = hostArgs,
                        useQuickJs = true,
                        allowUnconstrainedFormat = false,
                        forceMp4Merge = true
                    )
                )
            }
            clients.forEachIndexed { index, client ->
                strategies.add(
                    DownloadStrategy(
                        extractorArgs = "youtube:player_client=$client",
                        useQuickJs = true,
                        allowUnconstrainedFormat = index == clients.lastIndex,
                        forceMp4Merge = true
                    )
                )
            }
            // Final unconstrained fallback using yt-dlp default client
            strategies.add(
                DownloadStrategy(
                    extractorArgs = null,
                    useQuickJs = true,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = true
                )
            )
        } else {
            val hostArgs = hostOverride?.extractorArgs?.takeIf { it.isNotBlank() }
            strategies.add(
                DownloadStrategy(
                    extractorArgs = hostArgs,
                    useQuickJs = true,
                    allowUnconstrainedFormat = false,
                    forceMp4Merge = false
                )
            )
            strategies.add(
                DownloadStrategy(
                    extractorArgs = hostArgs,
                    useQuickJs = true,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = false
                )
            )
            strategies.add(
                DownloadStrategy(
                    extractorArgs = null,
                    useQuickJs = false,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = false,
                    allowAria2c = false
                )
            )
        }
        return strategies
    }

    fun build(
        task: DownloadTaskEntity,
        workDir: File,
        isAudio: Boolean,
        isM4aFast: Boolean,
        bitrate: Int,
        height: Int,
        strategy: DownloadStrategy,
        rules: ExtractionRules,
        hostOverride: HostRuleOverride?,
        cachedInfoFile: File?,
        qjsPath: String?,
        useRemoteComponents: Boolean,
        useAria2c: Boolean,
        forceIpv4: Boolean
    ): YoutubeDLRequest {
        val request = if (strategy.useCachedInfoJson && cachedInfoFile != null && cachedInfoFile.exists()) {
            YoutubeDLRequest(emptyList()).apply {
                addOption("--load-info-json", cachedInfoFile.absolutePath)
            }
        } else {
            YoutubeDLRequest(task.sourceUrl)
        }

        return request.apply {
            addOption("-o", "${workDir.absolutePath}/%(title).100s.%(ext)s")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--no-mtime")
            addOption("--continue")
            addOption("--socket-timeout", rules.socketTimeoutSeconds.toString())
            addOption("--retries", rules.retries.toString())
            addOption("--fragment-retries", rules.fragmentRetries.toString())

            if (rules.noCheckCertificates) {
                addOption("--no-check-certificates")
            }

            if (forceIpv4) {
                addOption("--force-ipv4")
            }

            hostOverride?.userAgent?.let { addOption("--user-agent", it) }
            hostOverride?.referer?.let { addOption("--referer", it) }

            if (useAria2c) {
                val conns = rules.aria2cConnections.coerceIn(1, 16)
                val minSplit = rules.aria2cMinSplitSize
                addOption("--downloader", "libaria2c.so")
                addOption(
                    "--downloader-args",
                    "aria2c:--min-split-size=$minSplit --max-connection-per-server=$conns --split=$conns --max-concurrent-downloads=$conns --file-allocation=none --summary-interval=1 --retry-wait=2 --max-tries=5"
                )
            } else {
                addOption("--concurrent-fragments", rules.concurrentFragments.coerceIn(1, 16).toString())
                addOption("--http-chunk-size", rules.httpChunkSize)
                addOption("--buffer-size", "64K")
                addOption("--throttled-rate", "100K")
            }

            if (strategy.useQuickJs && !qjsPath.isNullOrBlank()) {
                addOption("--js-runtimes", "quickjs:$qjsPath")
            }
            if (useRemoteComponents) {
                addOption("--remote-components", "ejs:github")
            }

            if (!strategy.extractorArgs.isNullOrBlank()) {
                addOption("--extractor-args", strategy.extractorArgs)
            }

            if (task.liveModeLabel == "DVR") {
                addOption("--live-from-start")
            }

            if (isAudio) {
                if (!strategy.allowUnconstrainedFormat) {
                    addOption("-f", buildAudioFormatSelector(preferM4a = isM4aFast))
                }
                addOption("-x")
                if (isM4aFast) {
                    // Stream-copy into M4A container whenever source is already AAC/M4A (no slow CPU re-encoding)
                    addOption("--audio-format", "m4a")
                    addOption("--audio-quality", "0")
                } else {
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "${bitrate}K")
                }
            } else {
                val trackLang = task.audioTrackLabel.takeIf {
                    it.isNotBlank() && !it.equals("Audio original", ignoreCase = true)
                }
                val preferStreamCopy = hostOverride?.preferStreamCopyMp4 ?: true
                addOption(
                    "-f",
                    buildVideoFormatSelector(
                        maxHeight = height,
                        audioLanguage = trackLang,
                        preferStreamCopyMp4 = preferStreamCopy && !strategy.allowUnconstrainedFormat
                    )
                )
                if (strategy.forceMp4Merge) {
                    addOption("--merge-output-format", "mp4")
                    addOption("--postprocessor-args", "Merger+ffmpeg_o:-movflags +faststart")
                }

                if (!task.subtitleLanguage.isNullOrBlank()) {
                    addOption("--write-subs")
                    addOption("--write-auto-subs")
                    addOption("--sub-langs", task.subtitleLanguage)
                    addOption("--convert-subs", "srt")
                    if (task.embedSubtitles) {
                        addOption("--embed-subs")
                    }
                }
            }
        }
    }

    fun isM4aTask(task: DownloadTaskEntity): Boolean = task.parsedFormat == DownloadFormat.AUDIO_M4A
}
