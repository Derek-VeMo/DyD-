package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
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
    ),
    SpeedDialSite(
        title = "Dailymotion",
        url = "https://www.dailymotion.com",
        subtitle = "Streams y series",
        icon = Icons.Rounded.PlayCircle,
        accent = Color(0xFF7E57C2)
    )
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ExploreBrowserScreen(
    browserState: BrowserUiState,
    isAnalyzing: Boolean,
    onStateChange: ((BrowserUiState) -> BrowserUiState) -> Unit,
    onAnalyzeMedia: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var addressDraft by remember(browserState.currentUrl, browserState.showSpeedDial) {
        mutableStateOf(if (browserState.showSpeedDial) "" else browserState.currentUrl)
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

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
                    detectedMediaUrl = detectDownloadablePageUrl(targetUrl)
                )
            }
            webViewRef?.loadUrl(targetUrl)
        }
    }

    BackHandler(enabled = !browserState.showSpeedDial) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onStateChange { it.copy(showSpeedDial = true, detectedMediaUrl = null) }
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
            // Compact browser address & controls bar
            Surface(
                color = CharcoalSurface,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = {
                                if (!browserState.showSpeedDial && webViewRef?.canGoBack() == true) {
                                    webViewRef?.goBack()
                                } else {
                                    onStateChange { it.copy(showSpeedDial = true, detectedMediaUrl = null) }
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
                                    IconButton(onClick = { addressDraft = "" }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.action_close),
                                            modifier = Modifier.size(16.dp)
                                        )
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

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Keep WebView mounted once opened so back/forward history survives speed-dial toggle
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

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

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (!url.isNullOrBlank()) {
                                        onStateChange {
                                            it.copy(
                                                currentUrl = url,
                                                isLoading = true,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true,
                                                detectedMediaUrl = detectDownloadablePageUrl(url)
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
                                    // Single-page apps like m.youtube.com update URL via history.pushState
                                    if (!url.isNullOrBlank()) {
                                        onStateChange {
                                            it.copy(
                                                currentUrl = url,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true,
                                                detectedMediaUrl = detectDownloadablePageUrl(url)
                                            )
                                        }
                                    }
                                }
                            }
                            webViewRef = this
                        }
                    },
                    update = { /* navigation handled imperatively */ },
                    modifier = Modifier.fillMaxSize()
                )

                // Speed Dial Overlay
                if (browserState.showSpeedDial) {
                    Surface(
                        color = ObsidianBg,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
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
        if (!browserState.showSpeedDial) {
            val detected = browserState.detectedMediaUrl != null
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
}

private fun resolveBrowserInput(input: String): String {
    val trimmed = input.trim()
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed
    }
    if (!trimmed.contains(' ') && trimmed.contains('.')) {
        return "https://$trimmed"
    }
    val encoded = URLEncoder.encode(trimmed, "UTF-8")
    return "https://m.youtube.com/results?search_query=$encoded"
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
    if (host.contains("soundcloud.com") && path.count { it == '/' } >= 2) return rawUrl
    if (host.contains("vimeo.com") && path.trim('/').all { it.isDigit() } && path.length > 2) return rawUrl
    if (host.contains("dailymotion.com") && path.contains("/video/")) return rawUrl
    return null
}
