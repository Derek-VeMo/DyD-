package com.example.data.remote

import com.example.data.local.DownloadTaskEntity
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
        isProtocolKnown: Boolean,
        forceDisabled: Boolean,
        strategyAllowsAria2c: Boolean
    ): Boolean {
        if (forceDisabled || !strategyAllowsAria2c || !aria2cAvailable || !rules.aria2cEnabled) return false
        if (isLiveTask) return false
        if (hostOverride?.disableAria2c == true) return false
        // Only enable aria2c when we know the source offers progressive HTTP streams without HLS/DASH
        if (!isProtocolKnown) return false
        if (rules.hlsNativeDownloader && hasFragmentedStreams) return false
        return hasProgressiveStreams
    }

    fun normalizeClientArg(rawClient: String?): String? {
        val cleaned = rawClient?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (cleaned.equals("default", ignoreCase = true) || cleaned.equals("auto", ignoreCase = true)) {
            return null
        }
        return if (cleaned.startsWith("youtube:", ignoreCase = true)) cleaned
        else "youtube:player_client=$cleaned"
    }

    /**
     * Builds at most 2 strategies to avoid slow client-switching cascades:
     * - Attempt 1: Cached info JSON (when valid) or yt-dlp's own native default client.
     * - Attempt 2: Single clean fallback (fresh native default if cached failed, or 1 configured fallback client).
     */
    fun buildStrategies(
        isYouTube: Boolean,
        rules: ExtractionRules,
        hostOverride: HostRuleOverride?,
        hasCachedInfo: Boolean
    ): List<DownloadStrategy> {
        val hostArgs = hostOverride?.extractorArgs?.takeIf { it.isNotBlank() }
        val configuredClients = rules.youtubeClients.map { normalizeClientArg(it) }
        val primaryFreshArg = if (isYouTube) {
            hostArgs ?: configuredClients.firstOrNull()
        } else {
            hostArgs
        }
        val fallbackYouTubeArg = if (isYouTube) {
            configuredClients.firstOrNull { it != primaryFreshArg }
                ?: if (primaryFreshArg != null) null else "youtube:player_client=web_embedded,web,tv"
        } else {
            null
        }

        return if (hasCachedInfo) {
            listOf(
                DownloadStrategy(
                    extractorArgs = null,
                    useQuickJs = false,
                    allowUnconstrainedFormat = false,
                    forceMp4Merge = isYouTube,
                    allowAria2c = !isYouTube,
                    useCachedInfoJson = true
                ),
                DownloadStrategy(
                    extractorArgs = primaryFreshArg,
                    useQuickJs = true,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = isYouTube,
                    allowAria2c = !isYouTube
                )
            )
        } else if (isYouTube) {
            listOf(
                DownloadStrategy(
                    extractorArgs = primaryFreshArg,
                    useQuickJs = true,
                    allowUnconstrainedFormat = false,
                    forceMp4Merge = true,
                    allowAria2c = false
                ),
                DownloadStrategy(
                    extractorArgs = fallbackYouTubeArg,
                    useQuickJs = true,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = true,
                    allowAria2c = false
                )
            ).distinctBy { it.extractorArgs to it.allowUnconstrainedFormat }
        } else {
            listOf(
                DownloadStrategy(
                    extractorArgs = primaryFreshArg,
                    useQuickJs = true,
                    allowUnconstrainedFormat = false,
                    forceMp4Merge = false,
                    allowAria2c = true
                ),
                DownloadStrategy(
                    extractorArgs = null,
                    useQuickJs = false,
                    allowUnconstrainedFormat = true,
                    forceMp4Merge = false,
                    allowAria2c = false
                )
            )
        }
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
            addOption("--socket-timeout", maxOf(rules.socketTimeoutSeconds, 15).toString())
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
                val conns = rules.aria2cConnections.coerceIn(1, 8)
                val minSplit = rules.aria2cMinSplitSize
                addOption("--downloader", "libaria2c.so")
                addOption(
                    "--downloader-args",
                    "aria2c:--min-split-size=$minSplit --max-connection-per-server=$conns --split=$conns --max-concurrent-downloads=$conns --file-allocation=none --summary-interval=1 --retry-wait=2 --max-tries=3"
                )
            } else {
                addOption("--concurrent-fragments", rules.concurrentFragments.coerceIn(1, 8).toString())
                if (!strategy.forceMp4Merge) {
                    addOption("--http-chunk-size", rules.httpChunkSize)
                }
                addOption("--buffer-size", "256K")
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

    fun isM4aTask(task: DownloadTaskEntity): Boolean = task.parsedFormat == com.example.data.model.DownloadFormat.AUDIO_M4A
}
