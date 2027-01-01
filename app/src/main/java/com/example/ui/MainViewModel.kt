package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.SettingsDataStore
import com.example.data.model.AppSettings
import com.example.data.model.AudioCodecPreference
import com.example.data.model.Availability
import com.example.data.model.DownloadConfig
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.EngineStatus
import com.example.data.model.ExtractionRulesStatus
import com.example.data.model.LiveCaptureMode
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PrefetchState
import com.example.data.model.RulesSource
import com.example.data.model.UpdateInfo
import com.example.data.model.UpdateState
import com.example.data.remote.MediaRepository
import com.example.data.remote.MediaUrlParser
import com.example.data.updater.AppUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

import com.example.data.model.BrowserBookmark
import com.example.data.model.BrowserUiState
import com.example.data.model.ClipboardPrompt

enum class AppTab {
    HOME,
    EXPLORE,
    QUEUE,
    LIBRARY,
    SETTINGS
}

class MainViewModel(
    private val repository: MediaRepository,
    private val settingsDataStore: SettingsDataStore,
    private val appUpdater: AppUpdater
) : ViewModel() {

    val tasks: StateFlow<List<DownloadTaskEntity>> = repository.tasksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<AppSettings> = settingsDataStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val bookmarks: StateFlow<List<BrowserBookmark>> = settingsDataStore.bookmarksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val engineStatus: StateFlow<EngineStatus> = repository.engineStatus

    val rulesStatus: StateFlow<ExtractionRulesStatus> = repository.rulesStatus

    val liveProgressInfo: StateFlow<Map<Long, String>> = repository.liveProgressInfo

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    private val _activeMediaInfo = MutableStateFlow<MediaInfo?>(null)
    val activeMediaInfo: StateFlow<MediaInfo?> = _activeMediaInfo.asStateFlow()

    private val _downloadConfig = MutableStateFlow(DownloadConfig())
    val downloadConfig: StateFlow<DownloadConfig> = _downloadConfig.asStateFlow()

    private val _showQuickMp3Dialog = MutableStateFlow(false)
    val showQuickMp3Dialog: StateFlow<Boolean> = _showQuickMp3Dialog.asStateFlow()

    private val _isUpdatingEngine = MutableStateFlow(false)
    val isUpdatingEngine: StateFlow<Boolean> = _isUpdatingEngine.asStateFlow()

    private val _isUpdatingRules = MutableStateFlow(false)
    val isUpdatingRules: StateFlow<Boolean> = _isUpdatingRules.asStateFlow()

    private val _prefetchState = MutableStateFlow<PrefetchState>(PrefetchState.Idle)
    val prefetchState: StateFlow<PrefetchState> = _prefetchState.asStateFlow()

    private val _clipboardPrompt = MutableStateFlow<ClipboardPrompt?>(null)
    val clipboardPrompt: StateFlow<ClipboardPrompt?> = _clipboardPrompt.asStateFlow()

    private val _browserState = MutableStateFlow(BrowserUiState())
    val browserState: StateFlow<BrowserUiState> = _browserState.asStateFlow()

    private val _tempCacheBytes = MutableStateFlow(0L)
    val tempCacheBytes: StateFlow<Long> = _tempCacheBytes.asStateFlow()

    private var lastHandledClipboardUrl: String? = null
    private var prefetchJob: Job? = null
    private var isSubmittingDownload = false
    private var isQuickExtracting = false

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            settingsDataStore.settingsFlow.collect { currentSettings ->
                repository.setMaxConcurrentDownloads(currentSettings.maxConcurrentDownloads)
            }
        }
        refreshTempCacheSize()
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        if (tab == AppTab.LIBRARY || tab == AppTab.SETTINGS) {
            refreshTempCacheSize()
        }
    }

    fun refreshTempCacheSize() {
        viewModelScope.launch {
            _tempCacheBytes.value = repository.getTempCacheSizeBytes()
        }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            val freed = repository.clearTempCache()
            _tempCacheBytes.value = repository.getTempCacheSizeBytes()
            val freedMb = freed / (1024.0 * 1024.0)
            emitMessage(
                if (freed > 0L) String.format(java.util.Locale.US, "Caché liberado: %.1f MB", freedMb)
                else "El caché temporal ya está limpio."
            )
        }
    }

    fun checkClipboardText(rawText: String?) {
        val extracted = MediaUrlParser.extractFirstUrl(rawText) ?: return
        if (extracted == lastHandledClipboardUrl) return
        if (extracted == _urlInput.value && _activeMediaInfo.value != null) return
        val hostLabel = friendlyPlatformLabel(extracted)
        _clipboardPrompt.value = ClipboardPrompt(url = extracted, hostLabel = hostLabel)
        // Warm up metadata immediately so tapping "Descargar" opens the sheet instantaneously
        schedulePrefetch(extracted, debounceMs = 0L)
    }

    fun acceptClipboardPrompt() {
        val prompt = _clipboardPrompt.value ?: return
        lastHandledClipboardUrl = prompt.url
        _clipboardPrompt.value = null
        _urlInput.value = prompt.url
        analyzeUrl(prompt.url, forceAudioMp3 = false)
    }

    fun dismissClipboardPrompt() {
        val prompt = _clipboardPrompt.value ?: return
        lastHandledClipboardUrl = prompt.url
        _clipboardPrompt.value = null
    }

    fun updateBrowserState(transform: (BrowserUiState) -> BrowserUiState) {
        var newlyDetected: String? = null
        _browserState.update { prev ->
            val next = transform(prev)
            if (next.detectedMediaUrl != null && next.detectedMediaUrl != prev.detectedMediaUrl) {
                newlyDetected = next.detectedMediaUrl
            }
            next
        }
        newlyDetected?.let { url ->
            schedulePrefetch(url, debounceMs = 100L)
        }
    }

    fun analyzeBrowserDetectedMedia() {
        val state = _browserState.value
        val target = state.detectedMediaUrl
            ?: state.sniffedMediaUrl
            ?: MediaUrlParser.extractFirstUrl(state.currentUrl)
        if (target.isNullOrBlank()) {
            emitMessage("Abre un video o sitio compatible para analizarlo.")
            return
        }
        _urlInput.value = target
        analyzeUrl(target, forceAudioMp3 = false)
    }

    fun addBrowserBookmark(title: String, rawUrl: String) {
        val trimmed = rawUrl.trim()
        val resolved = when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> ""
        }
        if (resolved.isBlank()) {
            emitMessage("Ingresa una dirección web válida (ej. twitch.tv).")
            return
        }
        viewModelScope.launch {
            settingsDataStore.addBookmark(title, resolved)
            emitMessage("Sitio guardado en tus favoritos.")
        }
    }

    fun removeBrowserBookmark(url: String) {
        viewModelScope.launch {
            settingsDataStore.removeBookmark(url)
            emitMessage("Sitio eliminado de favoritos.")
        }
    }

    private fun friendlyPlatformLabel(url: String): String {
        val host = runCatching { android.net.Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        return when {
            host.contains("youtube.com") || host.contains("youtu.be") -> "YouTube"
            host.contains("tiktok.com") -> "TikTok"
            host.contains("instagram.com") -> "Instagram"
            host.contains("facebook.com") || host.contains("fb.watch") -> "Facebook"
            host.contains("x.com") || host.contains("twitter.com") -> "X / Twitter"
            host.contains("soundcloud.com") -> "SoundCloud"
            else -> host.removePrefix("www.").removePrefix("m.").ifBlank { "Enlace web" }
        }
    }

    fun updateUrlInput(value: String) {
        _urlInput.value = value
        schedulePrefetch(value, debounceMs = 250L)
    }

    private fun schedulePrefetch(rawText: String, debounceMs: Long) {
        val candidate = MediaUrlParser.extractFirstUrl(rawText)
        if (candidate == null || !MediaUrlParser.isYouTubeUrl(candidate) ||
            MediaUrlParser.detectKind(candidate) == MediaKind.LIVE
        ) {
            prefetchJob?.cancel()
            prefetchJob = null
            _prefetchState.value = PrefetchState.Idle
            return
        }

        val currentReady = _prefetchState.value as? PrefetchState.Ready
        if (currentReady != null && currentReady.url == candidate) return
        val currentLoading = _prefetchState.value as? PrefetchState.Loading
        if (currentLoading != null && currentLoading.url == candidate) return

        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _prefetchState.value = PrefetchState.Loading(candidate)
            try {
                val res = repository.prefetchYouTubeInfo(candidate)
                res.onSuccess { info ->
                    _prefetchState.value = PrefetchState.Ready(
                        url = candidate,
                        mediaInfo = info,
                        latencyMs = info.resolutionLatencyMs,
                        usedNativeEngine = info.usedNativeEngine
                    )
                }.onFailure {
                    _prefetchState.value = PrefetchState.Fallback(candidate)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun openQuickMp3Dialog() {
        _showQuickMp3Dialog.value = true
    }

    fun dismissQuickMp3Dialog() {
        _showQuickMp3Dialog.value = false
    }

    fun reinitEngine() {
        viewModelScope.launch {
            repository.ensureEngineReady()
        }
    }

    fun updateEngine() {
        if (_isUpdatingEngine.value) return
        viewModelScope.launch {
            _isUpdatingEngine.value = true
            repository.updateEngineBinary(forceNightly = true)
                .onSuccess { msg -> emitMessage(msg) }
                .onFailure { err ->
                    emitMessage(err.localizedMessage ?: "No se pudo actualizar el motor yt-dlp.")
                }
            _isUpdatingEngine.value = false
        }
    }

    fun refreshRules() {
        if (_isUpdatingRules.value) return
        viewModelScope.launch {
            _isUpdatingRules.value = true
            val currentSettings = settingsDataStore.settingsFlow.first()
            repository.refreshExtractionRules(currentSettings.githubRepo, currentSettings.githubToken)
                .onSuccess { status ->
                    emitMessage("Reglas actualizadas (v${status.version} · ${status.updatedAt})")
                }
                .onFailure { err ->
                    emitMessage(
                        "No se pudieron actualizar las reglas (${err.localizedMessage ?: "sin red"}). Se mantiene el respaldo local."
                    )
                }
            _isUpdatingRules.value = false
        }
    }

    fun handleSharedText(rawText: String?) {
        val extracted = MediaUrlParser.extractFirstUrl(rawText)
        if (extracted != null) {
            _urlInput.value = extracted
            analyzeUrl(extracted, forceAudioMp3 = false)
        } else if (!rawText.isNullOrBlank()) {
            emitMessage("No se encontró un enlace de video compatible.")
        }
    }

    fun analyzeCurrentUrl() {
        val extracted = MediaUrlParser.extractFirstUrl(_urlInput.value)
        if (extracted == null) {
            emitMessage("Pega un enlace HTTP o HTTPS de un sitio compatible.")
            return
        }
        _urlInput.value = extracted
        analyzeUrl(extracted, forceAudioMp3 = false)
    }

    fun analyzeUrl(url: String, forceAudioMp3: Boolean) {
        if (_isAnalyzing.value) return
        val normalized = url.trim()
        viewModelScope.launch {
            val currentSettings = settingsDataStore.settingsFlow.first()
            val prefetched = (_prefetchState.value as? PrefetchState.Ready)
                ?.takeIf { it.url == normalized }
                ?.mediaInfo
            if (prefetched != null) {
                applyMediaInfoToSheet(prefetched, currentSettings, forceAudioMp3)
                return@launch
            }

            // If an identical prefetch is already in-flight, wait for it instead of firing a duplicate call
            val loadingSame = (_prefetchState.value as? PrefetchState.Loading)?.url == normalized
            if (loadingSame && prefetchJob?.isActive == true) {
                _isAnalyzing.value = true
                prefetchJob?.join()
                val joinedReady = (_prefetchState.value as? PrefetchState.Ready)
                    ?.takeIf { it.url == normalized }
                    ?.mediaInfo
                if (joinedReady != null) {
                    _isAnalyzing.value = false
                    applyMediaInfoToSheet(joinedReady, currentSettings, forceAudioMp3)
                    return@launch
                }
            } else {
                prefetchJob?.cancel()
                prefetchJob = null
            }

            _isAnalyzing.value = true
            _prefetchState.value = PrefetchState.Loading(normalized)
            val result = repository.fetchMediaInfo(normalized)
            _isAnalyzing.value = false
            result.onSuccess { info ->
                _prefetchState.value = PrefetchState.Ready(
                    url = normalized,
                    mediaInfo = info,
                    latencyMs = info.resolutionLatencyMs,
                    usedNativeEngine = info.usedNativeEngine
                )
                applyMediaInfoToSheet(info, currentSettings, forceAudioMp3)
            }.onFailure { err ->
                _prefetchState.value = PrefetchState.Idle
                emitMessage(err.localizedMessage ?: "No se pudo analizar el enlace.")
            }
        }
    }

    private fun applyMediaInfoToSheet(
        info: MediaInfo,
        currentSettings: AppSettings,
        forceAudioMp3: Boolean
    ) {
        val defaultSelectedPlaylist = info.playlistEntries
            .filter { it.availability == Availability.PUBLIC }
            .map { it.id }
            .toSet()
        val preferredTrack = info.audioTracks.firstOrNull {
            it.languageCode.equals(currentSettings.preferredAudioLanguage, ignoreCase = true)
        }?.id ?: info.audioTracks.firstOrNull()?.id ?: "orig"

        val defaultAudioEnum = if (currentSettings.defaultAudioFormat == AudioCodecPreference.M4A) {
            DownloadFormat.AUDIO_M4A
        } else {
            DownloadFormat.AUDIO_MP3
        }
        _downloadConfig.value = DownloadConfig(
            format = if (forceAudioMp3 || info.availableResolutions.isEmpty()) {
                defaultAudioEnum
            } else {
                DownloadFormat.VIDEO_HD
            },
            audioPreference = currentSettings.defaultAudioFormat,
            resolution = if (currentSettings.defaultResolution in info.availableResolutions) {
                currentSettings.defaultResolution
            } else {
                info.availableResolutions.firstOrNull { it == "720p" }
                    ?: info.availableResolutions.lastOrNull() ?: "720p"
            },
            audioBitrateKbps = currentSettings.defaultAudioBitrateKbps,
            includeSubtitles = currentSettings.defaultSubtitlesEnabled &&
                !forceAudioMp3 &&
                info.availableResolutions.isNotEmpty(),
            subtitleLanguage = currentSettings.defaultSubtitleLanguage,
            embedSubtitles = true,
            audioTrackId = preferredTrack,
            liveCaptureMode = LiveCaptureMode.FROM_LIVE_EDGE,
            selectedPlaylistIds = defaultSelectedPlaylist
        )
        _activeMediaInfo.value = info
    }

    fun quickExtractMp3(rawUrl: String) {
        if (isQuickExtracting) return
        val extracted = MediaUrlParser.extractFirstUrl(rawUrl)
        if (extracted == null) {
            emitMessage("Pega un enlace HTTP o HTTPS de un sitio compatible para extraer audio.")
            return
        }
        isQuickExtracting = true
        _showQuickMp3Dialog.value = false
        _urlInput.value = extracted
        viewModelScope.launch {
            try {
                // Enqueue directly without a blocking pre-analysis subprocess so extraction starts immediately
                val currentSettings = settingsDataStore.settingsFlow.first()
                val isM4a = currentSettings.defaultAudioFormat == AudioCodecPreference.M4A
                val detectedKind = MediaUrlParser.detectKind(extracted)
                val task = DownloadTaskEntity(
                    sourceUrl = extracted,
                    title = if (isM4a) "Audio rápido (M4A)" else "Audio rápido (MP3)",
                    channel = android.net.Uri.parse(extracted).host ?: "Fuente de audio",
                    thumbnailUrl = MediaUrlParser.thumbnailUrlForVideo(extracted),
                    mediaKind = detectedKind.name,
                    format = if (isM4a) DownloadFormat.AUDIO_M4A.name else DownloadFormat.AUDIO_MP3.name,
                    qualityLabel = if (isM4a) "M4A" else "${currentSettings.defaultAudioBitrateKbps} kbps",
                    audioTrackLabel = "Audio original",
                    status = DownloadStatus.QUEUED.name
                )
                val id = repository.enqueueTask(task)
                _selectedTab.value = AppTab.QUEUE
                emitMessage(
                    if (isM4a) "Extrayendo audio M4A rápido en tu teléfono."
                    else "Extrayendo MP3 (${currentSettings.defaultAudioBitrateKbps} kbps) en tu teléfono."
                )
                repository.scheduleDownloads(listOf(id), currentSettings.wifiOnly, currentSettings)
            } finally {
                isQuickExtracting = false
            }
        }
    }

    fun dismissConfigSheet() {
        _activeMediaInfo.value = null
    }

    fun updateDownloadConfig(transform: (DownloadConfig) -> DownloadConfig) {
        _downloadConfig.update(transform)
    }

    fun submitConfiguredDownload() {
        if (isSubmittingDownload) return
        val info = _activeMediaInfo.value ?: return
        val config = _downloadConfig.value
        if (info.availability == Availability.MEMBERS_ONLY) {
            emitMessage("No es posible descargar contenido solo para miembros sin autenticación.")
            return
        }
        isSubmittingDownload = true

        viewModelScope.launch {
            try {
                val currentSettings = settingsDataStore.settingsFlow.first()
                repository.setMaxConcurrentDownloads(currentSettings.maxConcurrentDownloads)
                val trackLabel = info.audioTracks.firstOrNull { it.id == config.audioTrackId }?.languageCode
                    ?.takeUnless { it == "orig" } ?: "Audio original"
                val qualityLabel = when (config.format) {
                    DownloadFormat.AUDIO_M4A -> "M4A"
                    DownloadFormat.AUDIO_MP3 -> "${config.audioBitrateKbps} kbps"
                    DownloadFormat.VIDEO_HD -> config.resolution
                }
                val subLang = if (config.includeSubtitles && config.format == DownloadFormat.VIDEO_HD) {
                    config.subtitleLanguage
                } else {
                    null
                }
                val liveLabel = if (info.kind == MediaKind.LIVE) {
                    if (config.liveCaptureMode == LiveCaptureMode.FROM_START_DVR) "DVR" else "EDGE"
                } else {
                    null
                }

                if (info.kind == MediaKind.PLAYLIST && info.playlistEntries.isNotEmpty()) {
                    val selected = info.playlistEntries.filter {
                        it.id in config.selectedPlaylistIds && it.availability == Availability.PUBLIC
                    }
                    if (selected.isEmpty()) {
                        emitMessage("Selecciona al menos un video público de la lista.")
                        return@launch
                    }
                    val skippedMembers = info.playlistEntries.count { it.availability == Availability.MEMBERS_ONLY }
                    val entities = selected.map { entry ->
                        DownloadTaskEntity(
                            sourceUrl = entry.url,
                            title = entry.title,
                            channel = entry.channel,
                            thumbnailUrl = entry.thumbnailUrl,
                            mediaKind = MediaKind.PLAYLIST.name,
                            format = config.format.name,
                            qualityLabel = qualityLabel,
                            subtitleLanguage = subLang,
                            embedSubtitles = config.embedSubtitles,
                            audioTrackLabel = trackLabel,
                            status = DownloadStatus.QUEUED.name
                        )
                    }
                    val ids = repository.enqueueTasks(entities)
                    _activeMediaInfo.value = null
                    val launchedFromExplore = _selectedTab.value == AppTab.EXPLORE
                    if (!launchedFromExplore) {
                        _selectedTab.value = AppTab.QUEUE
                    }
                    val skipNote = if (skippedMembers > 0) " ($skippedMembers solo miembros omitidos)" else ""
                    val msg = if (launchedFromExplore) {
                        "Descarga iniciada desde el navegador (${ids.size})$skipNote."
                    } else {
                        "${ids.size} elementos encolados$skipNote."
                    }
                    emitMessage(msg)
                    repository.scheduleDownloads(ids, currentSettings.wifiOnly, currentSettings)
                } else {
                    DownloadTaskEntity(
                        sourceUrl = info.url,
                        title = info.title,
                        channel = info.channel,
                        thumbnailUrl = info.thumbnailUrl,
                        mediaKind = info.kind.name,
                        format = config.format.name,
                        qualityLabel = qualityLabel,
                        subtitleLanguage = subLang,
                        embedSubtitles = config.embedSubtitles,
                        audioTrackLabel = trackLabel,
                        liveModeLabel = liveLabel,
                        status = DownloadStatus.QUEUED.name
                    ).let { task ->
                        val id = repository.enqueueTask(task)
                        _activeMediaInfo.value = null
                        val launchedFromExplore = _selectedTab.value == AppTab.EXPLORE
                        if (!launchedFromExplore) {
                            _selectedTab.value = AppTab.QUEUE
                        }
                        emitMessage(
                            if (launchedFromExplore) "Descarga iniciada desde el navegador."
                            else "Descarga iniciada en tu teléfono."
                        )
                        repository.scheduleDownloads(listOf(id), currentSettings.wifiOnly, currentSettings)
                    }
                }
            } finally {
                isSubmittingDownload = false
            }
        }
    }

    fun cancelTask(taskId: Long) {
        viewModelScope.launch { repository.cancelTask(taskId) }
    }

    fun pauseTask(taskId: Long) {
        viewModelScope.launch { repository.pauseTask(taskId) }
    }

    fun resumeTask(taskId: Long) {
        viewModelScope.launch {
            if (repository.resumeTask(taskId)) {
                val currentSettings = settingsDataStore.settingsFlow.first()
                repository.scheduleDownloads(listOf(taskId), currentSettings.wifiOnly, currentSettings)
            }
        }
    }

    fun retryTask(taskId: Long) {
        viewModelScope.launch {
            if (repository.resetForRetry(taskId)) {
                val currentSettings = settingsDataStore.settingsFlow.first()
                repository.scheduleDownloads(listOf(taskId), currentSettings.wifiOnly, currentSettings)
            }
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch { repository.deleteTask(taskId) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            val previous = settingsDataStore.settingsFlow.first()
            settingsDataStore.updateSettings(transform)
            val updated = settingsDataStore.settingsFlow.first()
            repository.setMaxConcurrentDownloads(updated.maxConcurrentDownloads)
            if (previous.wifiOnly != updated.wifiOnly) {
                repository.reschedulePendingForNetworkPolicy(updated.wifiOnly)
            }
        }
    }

    fun checkForUpdates(repoOverride: String? = null, tokenOverride: String? = null) {
        viewModelScope.launch {
            val currentSettings = settingsDataStore.settingsFlow.first()
            val targetRepo = (repoOverride ?: currentSettings.githubRepo).trim().trim('/')
            val targetToken = (tokenOverride ?: currentSettings.githubToken).trim()
            if (repoOverride != null || tokenOverride != null) {
                settingsDataStore.updateSettings {
                    it.copy(githubRepo = targetRepo, githubToken = targetToken)
                }
            }
            _updateState.value = UpdateState.Checking
            _updateState.value = appUpdater.checkForUpdates(
                repoInput = targetRepo,
                token = targetToken
            )
        }
    }

    fun startUpdateDownload(info: UpdateInfo) {
        viewModelScope.launch {
            val currentSettings = settingsDataStore.settingsFlow.first()
            _updateState.value = UpdateState.Downloading(0, info)
            val resultState = appUpdater.downloadAndVerifyApk(
                info = info,
                token = currentSettings.githubToken,
                onProgress = { pct -> _updateState.value = UpdateState.Downloading(pct, info) }
            )
            _updateState.value = resultState
            if (resultState is UpdateState.ReadyToInstall) {
                launchUpdateInstaller(resultState.apkPath)
            }
        }
    }

    fun launchUpdateInstaller(apkPath: String) {
        appUpdater.launchInstaller(apkPath).onFailure { err ->
            _updateState.value = UpdateState.Error(err.localizedMessage ?: "No se pudo abrir el instalador.")
        }
    }

    fun getInstallPermissionIntent() = appUpdater.createInstallPermissionIntent()

    fun getAppInfoIntent() = appUpdater.createAppInfoIntent()

    fun saveConflictApkToDownloads() {
        val conflict = _updateState.value as? UpdateState.SignatureConflict ?: return
        viewModelScope.launch {
            val fileName = "PulsoMedia-v${conflict.info.versionName}.apk"
            appUpdater.saveApkToPublicDownloads(conflict.apkPath, fileName)
                .onSuccess { uriStr ->
                    _updateState.value = conflict.copy(savedToDownloadsUri = uriStr)
                    emitMessage("APK guardado en Descargas/PulsoMedia")
                }
                .onFailure { err ->
                    emitMessage(err.localizedMessage ?: "No se pudo guardar el APK.")
                }
        }
    }

    fun onAppResumed() {
        val state = _updateState.value
        if (state is UpdateState.AwaitingInstallPermission && appUpdater.canInstallPackages()) {
            _updateState.value = UpdateState.ReadyToInstall(state.apkPath, state.info)
            launchUpdateInstaller(state.apkPath)
        }
    }

    fun dismissUpdateState() {
        _updateState.value = UpdateState.Idle
    }

    private fun emitMessage(message: String) {
        _events.tryEmit(message)
    }

    class Factory(
        private val repository: MediaRepository,
        private val settingsDataStore: SettingsDataStore,
        private val appUpdater: AppUpdater
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(repository, settingsDataStore, appUpdater) as T
        }
    }
}
