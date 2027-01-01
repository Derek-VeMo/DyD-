package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.DownloadTaskEntity
import com.example.ui.AppTab
import com.example.ui.MainViewModel
import com.example.ui.components.DownloadConfigSheet
import com.example.ui.components.QuickMp3Dialog
import com.example.ui.components.UpdateDialogs
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.QueueScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.CrimsonOnContainer
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PulsoMediaTheme
import kotlinx.coroutines.flow.collectLatest

import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import com.example.data.model.DownloadStatus
import com.example.ui.components.ClipboardBanner
import com.example.ui.screens.ExploreBrowserScreen

private data class NavDestination(
    val tab: AppTab,
    val labelRes: Int,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector,
    val tag: String
)

private val NAV_ITEMS = listOf(
    NavDestination(AppTab.HOME, R.string.nav_home, Icons.Rounded.Home, Icons.Outlined.Home, "nav_home"),
    NavDestination(AppTab.EXPLORE, R.string.nav_explore, Icons.Rounded.Explore, Icons.Outlined.Explore, "nav_explore"),
    NavDestination(AppTab.QUEUE, R.string.nav_queue, Icons.Rounded.DownloadForOffline, Icons.Outlined.DownloadForOffline, "nav_queue"),
    NavDestination(AppTab.LIBRARY, R.string.nav_library, Icons.Rounded.VideoLibrary, Icons.Outlined.VideoLibrary, "nav_library"),
    NavDestination(AppTab.SETTINGS, R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val container = (application as PulsoApp).container
        MainViewModel.Factory(
            repository = container.mediaRepository,
            settingsDataStore = container.settingsDataStore,
            appUpdater = container.appUpdater
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        setContent {
            PulsoMediaTheme {
                PulsoRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            inspectClipboardForMediaUrl()
        }
    }

    private fun inspectClipboardForMediaUrl() {
        runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java) ?: return
            if (!clipboard.hasPrimaryClip()) return
            val desc = clipboard.primaryClipDescription ?: return
            val hasText = desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
            if (!hasText) return
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            viewModel.checkClipboardText(clipText)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            viewModel.handleSharedText(sharedText)
        }
    }
}

@Composable
private fun PulsoRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val isAnalyzing by viewModel.isAnalyzing.collectAsStateWithLifecycle()
    val activeMediaInfo by viewModel.activeMediaInfo.collectAsStateWithLifecycle()
    val downloadConfig by viewModel.downloadConfig.collectAsStateWithLifecycle()
    val showQuickMp3 by viewModel.showQuickMp3Dialog.collectAsStateWithLifecycle()
    val engineStatus by viewModel.engineStatus.collectAsStateWithLifecycle()
    val rulesStatus by viewModel.rulesStatus.collectAsStateWithLifecycle()
    val isUpdatingEngine by viewModel.isUpdatingEngine.collectAsStateWithLifecycle()
    val isUpdatingRules by viewModel.isUpdatingRules.collectAsStateWithLifecycle()
    val prefetchState by viewModel.prefetchState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val liveProgressInfo by viewModel.liveProgressInfo.collectAsStateWithLifecycle()
    val clipboardPrompt by viewModel.clipboardPrompt.collectAsStateWithLifecycle()
    val browserState by viewModel.browserState.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val tempCacheBytes by viewModel.tempCacheBytes.collectAsStateWithLifecycle()

    val activeQueueCount = remember(tasks) {
        tasks.count {
            it.parsedStatus == DownloadStatus.QUEUED ||
                it.parsedStatus == DownloadStatus.ANALYZING ||
                it.parsedStatus == DownloadStatus.DOWNLOADING ||
                it.parsedStatus == DownloadStatus.CONVERTING
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Notifications remain gracefully skipped if denied */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { message ->
            val isBrowserStart = message.contains("navegador", ignoreCase = true)
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = if (isBrowserStart) "Ver cola" else null,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed && isBrowserStart) {
                viewModel.selectTab(AppTab.QUEUE)
            }
        }
    }

    var exploreMounted by remember { mutableStateOf(selectedTab == AppTab.EXPLORE) }
    LaunchedEffect(selectedTab) {
        if (selectedTab == AppTab.EXPLORE) {
            exploreMounted = true
        }
    }

    BackHandler(enabled = selectedTab != AppTab.HOME) {
        viewModel.selectTab(AppTab.HOME)
    }

    val openTask: (DownloadTaskEntity) -> Unit = { task ->
        val uriStr = task.localUri
        if (!uriStr.isNullOrBlank()) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(uriStr), task.mimeType ?: "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
            }.onFailure {
                uiScope.launch {
                    snackbarHostState.showSnackbar("No hay una app disponible para abrir este archivo.")
                }
            }
        }
    }

    val shareTask: (DownloadTaskEntity) -> Unit = { task ->
        val uriStr = task.localUri
        val shareIntent = if (!uriStr.isNullOrBlank()) {
            Intent(Intent.ACTION_SEND).apply {
                type = task.mimeType ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, task.sourceUrl)
            }
        }
        runCatching {
            context.startActivity(Intent.createChooser(shareIntent, task.title))
        }.onFailure {
            uiScope.launch {
                snackbarHostState.showSnackbar("No se pudo compartir este archivo.")
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            floatingActionButton = {
                if (selectedTab == AppTab.HOME || selectedTab == AppTab.QUEUE || selectedTab == AppTab.LIBRARY) {
                    ExtendedFloatingActionButton(
                        onClick = { viewModel.openQuickMp3Dialog() },
                        containerColor = CrimsonCore,
                        contentColor = Color.White,
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Audiotrack,
                                contentDescription = stringResource(R.string.quick_mp3_fab),
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.quick_mp3_fab),
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        modifier = Modifier.testTag("fab_quick_mp3")
                    )
                }
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        tonalElevation = 0.dp
                    ) {
                        NAV_ITEMS.forEach { dest ->
                            val selected = selectedTab == dest.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(dest.tab) },
                                icon = {
                                    if (dest.tab == AppTab.QUEUE && activeQueueCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge(containerColor = CrimsonCore, contentColor = Color.White) {
                                                    Text(activeQueueCount.toString())
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                                contentDescription = stringResource(dest.labelRes)
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                alwaysShowLabel = true,
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = CrimsonOnContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = CrimsonContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        NAV_ITEMS.forEach { dest ->
                            val selected = selectedTab == dest.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(dest.tab) },
                                icon = {
                                    if (dest.tab == AppTab.QUEUE && activeQueueCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge(containerColor = CrimsonCore, contentColor = Color.White) {
                                                    Text(activeQueueCount.toString())
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                                contentDescription = stringResource(dest.labelRes)
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    }
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = CrimsonOnContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = CrimsonContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val isExplore = selectedTab == AppTab.EXPLORE
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (isExplore) Modifier else Modifier.widthIn(max = 760.dp))
                    ) {
                        ClipboardBanner(
                            prompt = clipboardPrompt,
                            onAccept = viewModel::acceptClipboardPrompt,
                            onDismiss = viewModel::dismissClipboardPrompt
                        )

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            if (exploreMounted) {
                                ExploreBrowserScreen(
                                    isActive = isExplore,
                                    browserState = browserState,
                                    bookmarks = bookmarks,
                                    isAnalyzing = isAnalyzing,
                                    onStateChange = viewModel::updateBrowserState,
                                    onAnalyzeMedia = viewModel::analyzeBrowserDetectedMedia,
                                    onAddBookmark = viewModel::addBrowserBookmark,
                                    onRemoveBookmark = viewModel::removeBrowserBookmark
                                )
                            }

                            if (!isExplore) {
                                Surface(
                                    color = ObsidianBg,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    when (selectedTab) {
                                        AppTab.HOME -> HomeScreen(
                                            urlInput = urlInput,
                                            isAnalyzing = isAnalyzing,
                                            engineStatus = engineStatus,
                                            recentTasks = tasks,
                                            onUrlChange = viewModel::updateUrlInput,
                                            onAnalyzeClick = viewModel::analyzeCurrentUrl,
                                            onOpenQuickMp3 = viewModel::openQuickMp3Dialog,
                                            onOpenExplore = { viewModel.selectTab(AppTab.EXPLORE) },
                                            onOpenSettings = { viewModel.selectTab(AppTab.SETTINGS) },
                                            onOpenQueue = { viewModel.selectTab(AppTab.QUEUE) },
                                            onCancelTask = viewModel::cancelTask,
                                            onPauseTask = viewModel::pauseTask,
                                            onResumeTask = viewModel::resumeTask,
                                            onRetryTask = viewModel::retryTask,
                                            onDeleteTask = viewModel::deleteTask,
                                            onOpenTask = openTask,
                                            onShareTask = shareTask,
                                            liveProgressInfo = liveProgressInfo,
                                            prefetchState = prefetchState
                                        )
                                        AppTab.EXPLORE -> Unit
                                        AppTab.QUEUE -> QueueScreen(
                                            tasks = tasks,
                                            onCancelTask = viewModel::cancelTask,
                                            onPauseTask = viewModel::pauseTask,
                                            onResumeTask = viewModel::resumeTask,
                                            onRetryTask = viewModel::retryTask,
                                            onDeleteTask = viewModel::deleteTask,
                                            onOpenTask = openTask,
                                            onShareTask = shareTask,
                                            liveProgressInfo = liveProgressInfo
                                        )
                                        AppTab.LIBRARY -> LibraryScreen(
                                            tasks = tasks,
                                            tempCacheBytes = tempCacheBytes,
                                            onClearTempCache = viewModel::clearTempCache,
                                            onDeleteTask = viewModel::deleteTask,
                                            onOpenTask = openTask,
                                            onShareTask = shareTask
                                        )
                                        AppTab.SETTINGS -> SettingsScreen(
                                            settings = settings,
                                            engineStatus = engineStatus,
                                            rulesStatus = rulesStatus,
                                            isUpdatingEngine = isUpdatingEngine,
                                            isUpdatingRules = isUpdatingRules,
                                            tempCacheBytes = tempCacheBytes,
                                            onClearTempCache = viewModel::clearTempCache,
                                            onUpdateSettings = viewModel::updateSettings,
                                            onReinitEngine = viewModel::reinitEngine,
                                            onUpdateEngine = viewModel::updateEngine,
                                            onRefreshRules = viewModel::refreshRules,
                                            onCheckUpdates = { repo, token -> viewModel.checkForUpdates(repo, token) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Download Configuration Modal Bottom Sheet
    activeMediaInfo?.let { info ->
        DownloadConfigSheet(
            mediaInfo = info,
            config = downloadConfig,
            onConfigChange = viewModel::updateDownloadConfig,
            onSubmit = viewModel::submitConfiguredDownload,
            onDismiss = viewModel::dismissConfigSheet
        )
    }

    // Fast MP3 Extraction Dialog
    if (showQuickMp3) {
        QuickMp3Dialog(
            defaultAudioFormat = settings.defaultAudioFormat,
            defaultBitrateKbps = settings.defaultAudioBitrateKbps,
            initialUrl = urlInput,
            onExtract = viewModel::quickExtractMp3,
            onDismiss = viewModel::dismissQuickMp3Dialog
        )
    }

    // Self-Updater Dialogs
    UpdateDialogs(
        state = updateState,
        onStartDownload = viewModel::startUpdateDownload,
        onOpenInstallPermission = {
            runCatching { context.startActivity(viewModel.getInstallPermissionIntent()) }
        },
        onSaveConflictApk = viewModel::saveConflictApkToDownloads,
        onOpenAppInfo = {
            runCatching { context.startActivity(viewModel.getAppInfoIntent()) }
        },
        onRetryInstall = viewModel::launchUpdateInstaller,
        onDismiss = viewModel::dismissUpdateState
    )
}
