package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.model.BrowserBookmark
import com.example.data.model.BrowserUiState
import com.example.data.remote.MediaUrlParser
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.CrimsonCore
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import java.net.URLEncoder
import java.util.Locale

private data class SpeedDialSite(
    val title: String,
    val url: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color
)

private val SPEED_DIAL_SITES = listOf(
    SpeedDialSite(
        title = "Google",
        url = "https://www.google.com",
        subtitle = "Navega cualquier web",
        icon = Icons.Rounded.TravelExplore,
        accent = Color(0xFF4285F4)
    ),
    SpeedDialSite(
        title = "YouTube",
        url = "https://m.youtube.com",
        subtitle = "Videos, música y HD",
        icon = Icons.Rounded.SmartDisplay,
        accent = Color(0xFFD32F2F)
    ),
    SpeedDialSite(
        title = "TikTok",
        url = "https://www.tiktok.com",
        subtitle = "Clips sin marca",
        icon = Icons.Rounded.MusicNote,
        accent = Color(0xFF00BFA5)
    ),
    SpeedDialSite(
        title = "Instagram",
        url = "https://www.instagram.com",
        subtitle = "Reels y publicaciones",
        icon = Icons.Rounded.PlayCircle,
        accent = Color(0xFFE91E63)
    ),
    SpeedDialSite(
        title = "Facebook",
        url = "https://m.facebook.com",
        subtitle = "Watch y videos",
        icon = Icons.Rounded.Public,
        accent = Color(0xFF1976D2)
    ),
    SpeedDialSite(
        title = "Twitch",
        url = "https://m.twitch.tv",
        subtitle = "Clips y streams",
        icon = Icons.Rounded.LiveTv,
        accent = Color(0xFF9146FF)
    ),
    SpeedDialSite(
        title = "Reddit",
        url = "https://www.reddit.com",
        subtitle = "Foros y videos",
        icon = Icons.Rounded.Forum,
        accent = Color(0xFFFF4500)
    ),
    SpeedDialSite(
        title = "X / Twitter",
        url = "https://x.com",
        subtitle = "Clips y estados",
        icon = Icons.Rounded.Language,
        accent = Color(0xFF90A4AE)
    ),
    SpeedDialSite(
        title = "SoundCloud",
        url = "https://m.soundcloud.com",
        subtitle = "Pistas de audio",
        icon = Icons.Rounded.Audiotrack,
        accent = Color(0xFFFF6D00)
    ),
    SpeedDialSite(
        title = "Vimeo",
        url = "https://vimeo.com",
        subtitle = "Cine y HD",
        icon = Icons.Rounded.VideoLibrary,
        accent = Color(0xFF29B6F6)
    )
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ExploreBrowserScreen(
    isActive: Boolean,
    browserState: BrowserUiState,
    bookmarks: List<BrowserBookmark>,
    isAnalyzing: Boolean,
    onStateChange: ((BrowserUiState) -> BrowserUiState) -> Unit,
    onAnalyzeMedia: () -> Unit,
    onAddBookmark: (title: String, url: String) -> Unit,
    onRemoveBookmark: (url: String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var addressDraft by remember(browserState.currentUrl, browserState.showSpeedDial) {
        mutableStateOf(if (browserState.showSpeedDial) "" else browserState.currentUrl)
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showAddBookmarkDialog by remember { mutableStateOf(false) }

    val isCurrentBookmarked = remember(bookmarks, browserState.currentUrl) {
        bookmarks.any { it.url.equals(browserState.currentUrl, ignoreCase = true) }
    }

    val navigateToInput: (String) -> Unit = { raw ->
        val trimmed = raw.trim()
        if (trimmed.isNotBlank()) {
            val targetUrl = resolveBrowserInput(trimmed)
            focusManager.clearFocus()
            onStateChange {
                it.copy(
                    currentUrl = targetUrl,
                    showSpeedDial = false,
                    isLoading = true,
                    detectedMediaUrl = detectDownloadablePageUrl(targetUrl),
                    sniffedMediaUrl = null
                )
            }
            webViewRef?.loadUrl(targetUrl)
        }
    }

    BackHandler(enabled = isActive && !browserState.showSpeedDial) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onStateChange { it.copy(showSpeedDial = true, detectedMediaUrl = null, sniffedMediaUrl = null) }
        }
    }

    LaunchedEffect(isActive, browserState.showSpeedDial) {
        val wv = webViewRef ?: return@LaunchedEffect
        val shouldShowWeb = isActive && !browserState.showSpeedDial
        wv.visibility = if (shouldShowWeb) android.view.View.VISIBLE else android.view.View.GONE
        if (isActive) {
            wv.onResume()
            wv.invalidate()
            if (!browserState.showSpeedDial && wv.url.isNullOrBlank() && browserState.currentUrl.isNotBlank()) {
                wv.loadUrl(browserState.currentUrl)
            }
        } else {
            wv.onPause()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .testTag("explore_screen")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Keep slot 0 fixed as a Box so AndroidView in slot 1 never moves in the Compose tree
            Box(modifier = Modifier.fillMaxWidth()) {
                if (isActive) {
                    Surface(
                        color = CharcoalSurface,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        if (!browserState.showSpeedDial && webViewRef?.canGoBack() == true) {
                                            webViewRef?.goBack()
                                        } else {
                                            onStateChange {
                                                it.copy(
                                                    showSpeedDial = true,
                                                    detectedMediaUrl = null,
                                                    sniffedMediaUrl = null
                                                )
                                            }
                                        }
                                    },
                                    enabled = !browserState.showSpeedDial,
                                    modifier = Modifier.testTag("browser_back_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = stringResource(R.string.browser_back),
                                        tint = if (!browserState.showSpeedDial) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                if (!browserState.showSpeedDial && browserState.canGoForward) {
                                    IconButton(
                                        onClick = { webViewRef?.goForward() },
                                        modifier = Modifier.testTag("browser_forward_btn")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                            contentDescription = stringResource(R.string.browser_forward),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = addressDraft,
                                    onValueChange = { addressDraft = it },
                                    placeholder = {
                                        Text(
                                            text = stringResource(R.string.browser_address_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    singleLine = true,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Search,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    trailingIcon = {
                                        if (addressDraft.isNotBlank()) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(
                                                    onClick = { navigateToInput(addressDraft) },
                                                    modifier = Modifier.testTag("browser_go_btn")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                                        contentDescription = stringResource(R.string.browser_go),
                                                        tint = CrimsonCore,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                IconButton(onClick = { addressDraft = "" }) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = stringResource(R.string.action_close),
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(onGo = { navigateToInput(addressDraft) }),
                                    shape = RoundedCornerShape(14.dp),
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = CrimsonCore,
                                        unfocusedBorderColor = HairlineBorder,
                                        focusedContainerColor = ElevatedSlate,
                                        unfocusedContainerColor = ElevatedSlate
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("browser_address_input")
                                )

                                if (!browserState.showSpeedDial) {
                                    IconButton(
                                        onClick = {
                                            if (isCurrentBookmarked) {
                                                onRemoveBookmark(browserState.currentUrl)
                                            } else {
                                                onAddBookmark(browserState.pageTitle, browserState.currentUrl)
                                            }
                                        },
                                        modifier = Modifier.testTag("browser_bookmark_btn")
                                    ) {
                                        Icon(
                                            imageVector = if (isCurrentBookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                            contentDescription = stringResource(
                                                if (isCurrentBookmarked) R.string.browser_bookmark_remove
                                                else R.string.browser_bookmark_add
                                            ),
                                            tint = if (isCurrentBookmarked) Color(0xFFFFCA28) else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            if (browserState.isLoading) webViewRef?.stopLoading()
                                            else webViewRef?.reload()
                                        },
                                        modifier = Modifier.testTag("browser_reload_btn")
                                    ) {
                                        Icon(
                                            imageVector = if (browserState.isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                            contentDescription = stringResource(R.string.browser_reload),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = {
                                        onStateChange {
                                            it.copy(
                                                showSpeedDial = !it.showSpeedDial,
                                                detectedMediaUrl = if (!it.showSpeedDial) null else detectDownloadablePageUrl(it.currentUrl)
                                            )
                                        }
                                    },
                                    modifier = Modifier.testTag("browser_speed_dial_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Apps,
                                        contentDescription = stringResource(R.string.browser_speed_dial),
                                        tint = if (browserState.showSpeedDial) CrimsonCore else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            if (!browserState.showSpeedDial && browserState.isLoading) {
                                LinearProgressIndicator(
                                    progress = { (browserState.progress / 100f).coerceIn(0.05f, 1f) },
                                    color = CrimsonCore,
                                    trackColor = ElevatedSlate,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(2.dp)
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Keep WebView mounted once opened so back/forward history and GPU surface survive tab switches
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.parseColor("#0E0F13"))
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)
                            settings.mediaPlaybackRequiresUserGesture = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.userAgentString = settings.userAgentString.replace("; wv", "")

                            setDownloadListener { url, _, _, mimetype, _ ->
                                val lower = url.lowercase(Locale.ROOT)
                                val isMediaMime = mimetype?.startsWith("video/") == true ||
                                    mimetype?.startsWith("audio/") == true
                                if (isMediaMime || isSniffedMediaUrl(lower)) {
                                    post {
                                        onStateChange {
                                            it.copy(
                                                detectedMediaUrl = url,
                                                sniffedMediaUrl = url
                                            )
                                        }
                                        onAnalyzeMedia()
                                    }
                                }
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    onStateChange {
                                        it.copy(
                                            progress = newProgress,
                                            isLoading = newProgress in 1..99
                                        )
                                    }
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) {
                                        onStateChange { it.copy(pageTitle = title) }
                                    }
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    return !(url.startsWith("http://") || url.startsWith("https://"))
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString()
                                    if (reqUrl != null && isSniffedMediaUrl(reqUrl)) {
                                        post {
                                            onStateChange { prev ->
                                                if (prev.sniffedMediaUrl == reqUrl) prev
                                                else prev.copy(sniffedMediaUrl = reqUrl)
                                            }
                                        }
                                    }
                                    return null
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (!url.isNullOrBlank()) {
                                        onStateChange {
                                            it.copy(
                                                currentUrl = url,
                                                isLoading = true,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true,
                                                detectedMediaUrl = detectDownloadablePageUrl(url),
                                                sniffedMediaUrl = null
                                            )
                                        }
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) {
                                        onStateChange {
                                            it.copy(
                                                currentUrl = url,
                                                isLoading = false,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true,
                                                detectedMediaUrl = detectDownloadablePageUrl(url)
                                                    ?: it.detectedMediaUrl
                                            )
                                        }
                                    }
                                }

                                override fun doUpdateVisitedHistory(
                                    view: WebView?,
                                    url: String?,
                                    isReload: Boolean
                                ) {
                                    if (!url.isNullOrBlank()) {
                                        onStateChange {
                                            it.copy(
                                                currentUrl = url,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true,
                                                detectedMediaUrl = detectDownloadablePageUrl(url),
                                                sniffedMediaUrl = if (url == it.currentUrl) it.sniffedMediaUrl else null
                                            )
                                        }
                                    }
                                }
                            }
                            webViewRef = this
                            if (!browserState.showSpeedDial && browserState.currentUrl.isNotBlank()) {
                                loadUrl(browserState.currentUrl)
                            }
                        }
                    },
                    update = { wv ->
                        val shouldShowWeb = isActive && !browserState.showSpeedDial
                        val targetVis = if (shouldShowWeb) android.view.View.VISIBLE else android.view.View.GONE
                        if (wv.visibility != targetVis) {
                            wv.visibility = targetVis
                        }
                        if (shouldShowWeb) {
                            wv.onResume()
                            if (wv.url.isNullOrBlank() && browserState.currentUrl.isNotBlank()) {
                                wv.loadUrl(browserState.currentUrl)
                            }
                        } else if (!isActive) {
                            wv.onPause()
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Speed Dial & Bookmarks Overlay
                if (isActive && browserState.showSpeedDial) {
                    Surface(
                        color = ObsidianBg,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.browser_speed_dial_title),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = stringResource(R.string.browser_speed_dial_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // User's Custom Saved Sites ("Mis sitios guardados")
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Bookmark,
                                            contentDescription = null,
                                            tint = CrimsonCore,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.browser_my_sites),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = { showAddBookmarkDialog = true },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, CrimsonCore.copy(alpha = 0.6f)),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("browser_add_site_btn")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            tint = CrimsonCore,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.browser_add_site),
                                            color = CrimsonCore,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }

                                if (bookmarks.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        bookmarks.forEach { bookmark ->
                                            Surface(
                                                color = CharcoalSurface,
                                                shape = RoundedCornerShape(12.dp),
                                                border = BorderStroke(1.dp, HairlineBorder),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable { navigateToInput(bookmark.url) }
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier.padding(start = 12.dp, end = 2.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Public,
                                                        contentDescription = null,
                                                        tint = CrimsonCore,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = bookmark.title,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    IconButton(onClick = { onRemoveBookmark(bookmark.url) }) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Close,
                                                            contentDescription = stringResource(R.string.browser_bookmark_remove),
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 148.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(bottom = 88.dp)
                            ) {
                                items(SPEED_DIAL_SITES, key = { it.title }) { site ->
                                    Surface(
                                        color = CharcoalSurface,
                                        shape = MaterialTheme.shapes.large,
                                        border = BorderStroke(1.dp, HairlineBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(MaterialTheme.shapes.large)
                                            .clickable { navigateToInput(site.url) }
                                            .testTag("speed_dial_${site.title.lowercase(Locale.ROOT)}")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            horizontalAlignment = Alignment.Start
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(CircleShape)
                                                    .background(site.accent.copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = site.icon,
                                                    contentDescription = site.title,
                                                    tint = site.accent,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = site.title,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = site.subtitle,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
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
        }

        // Snaptube-style Floating Media Download Pill when inside browser
        if (isActive && !browserState.showSpeedDial) {
            val detected = browserState.detectedMediaUrl != null || browserState.sniffedMediaUrl != null
            val pulseTransition = rememberInfiniteTransition(label = "dl_pill_pulse")
            val scale by pulseTransition.animateFloat(
                initialValue = 1f,
                targetValue = if (detected) 1.05f else 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(750),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "dl_pill_scale"
            )

            ExtendedFloatingActionButton(
                onClick = { if (!isAnalyzing) onAnalyzeMedia() },
                containerColor = if (detected) CrimsonCore else ElevatedSlate,
                contentColor = if (detected) Color.White else MaterialTheme.colorScheme.onSurface,
                icon = {
                    if (isAnalyzing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = stringResource(R.string.browser_download_pill),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                text = {
                    AnimatedContent(targetState = detected, label = "pill_label") { isDetected ->
                        Text(
                            text = if (isDetected) {
                                stringResource(R.string.browser_download_pill)
                            } else {
                                stringResource(R.string.browser_analyze_page)
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
                    .scale(scale)
                    .testTag("browser_floating_download_btn")
            )
        }
    }

    if (showAddBookmarkDialog) {
        AddBookmarkDialog(
            onSave = { title, url ->
                showAddBookmarkDialog = false
                onAddBookmark(title, url)
            },
            onDismiss = { showAddBookmarkDialog = false }
        )
    }
}

@Composable
private fun AddBookmarkDialog(
    onSave: (title: String, url: String) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        title = { Text(stringResource(R.string.browser_add_site)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.browser_site_title_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.browser_site_url_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (url.isNotBlank()) onSave(title.ifBlank { url }, url)
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title.ifBlank { url }, url) },
                enabled = url.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CrimsonCore, contentColor = Color.White),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun resolveBrowserInput(input: String): String {
    val trimmed = input.trim()
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed
    }
    if (!trimmed.contains(' ') && (trimmed.contains('.') || trimmed.startsWith("localhost"))) {
        return "https://$trimmed"
    }
    val encoded = URLEncoder.encode(trimmed, "UTF-8")
    return "https://www.google.com/search?q=$encoded"
}

private fun isSniffedMediaUrl(rawUrl: String): Boolean {
    val lower = rawUrl.lowercase(Locale.ROOT)
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    val path = lower.substringBefore('?').substringBefore('#')
    if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".vtt") ||
        path.endsWith(".srt") || path.endsWith(".jpg") || path.endsWith(".png") || path.endsWith(".webp")
    ) {
        return false
    }
    if (path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".mpd") ||
        path.endsWith(".webm") || path.endsWith(".mp3") || path.endsWith(".m4a")
    ) {
        return true
    }
    return lower.contains("mime=video") || lower.contains("mime%3dvideo")
}

internal fun detectDownloadablePageUrl(rawUrl: String): String? {
    if (!MediaUrlParser.isValidMediaUrl(rawUrl)) return null
    val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val path = uri.path.orEmpty().lowercase(Locale.ROOT)
    val query = uri.query.orEmpty()

    if (host.contains("youtube.com") || host.contains("youtu.be")) {
        if (MediaUrlParser.extractVideoId(rawUrl) != null || MediaUrlParser.extractPlaylistId(rawUrl) != null) {
            return rawUrl
        }
        return null
    }
    if (host.contains("tiktok.com") && (path.contains("/video/") || path.contains("/t/"))) return rawUrl
    if (host.contains("instagram.com") && (path.contains("/reel/") || path.contains("/p/") || path.contains("/tv/"))) return rawUrl
    if (host.contains("facebook.com") && (path.contains("/watch") || path.contains("/reel") || path.contains("/videos") || query.contains("v="))) return rawUrl
    if ((host.contains("x.com") || host.contains("twitter.com")) && path.contains("/status/")) return rawUrl
    if (host.contains("twitch.tv") && (path.contains("/videos/") || path.contains("/clip/") || host.startsWith("clips."))) return rawUrl
    if (host.contains("reddit.com") && path.contains("/comments/")) return rawUrl
    if (host.contains("pinterest.") && path.contains("/pin/")) return rawUrl
    if (host.contains("rumble.com") && path.endsWith(".html")) return rawUrl
    if (host.contains("odysee.com") && path.count { it == '/' } >= 2) return rawUrl
    if (host.contains("bilibili.com") && path.contains("/video/")) return rawUrl
    if (host.contains("streamable.com") && path.length > 3) return rawUrl
    if (host.contains("bandcamp.com") && (path.contains("/track/") || path.contains("/album/"))) return rawUrl
    if (host.contains("kick.com") && (path.contains("/video/") || query.contains("clip="))) return rawUrl
    if (host.contains("vk.com") && (path.contains("video") || query.contains("z=video"))) return rawUrl
    if (host.contains("soundcloud.com") && path.count { it == '/' } >= 2) return rawUrl
    if (host.contains("vimeo.com") && path.trim('/').all { it.isDigit() } && path.length > 2) return rawUrl
    if (host.contains("dailymotion.com") && path.contains("/video/")) return rawUrl
    return null
}
