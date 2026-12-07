package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.downloads.DownloadSheetContent
import com.hyperdm.app.downloads.VideoReadyBanner
import org.mozilla.geckoview.GeckoView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(viewModel: BrowserViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sheetState by viewModel.sheetState.collectAsStateWithLifecycle()
    val videoReady by viewModel.videoReady.collectAsStateWithLifecycle()
    val revealed by viewModel.revealed.collectAsStateWithLifecycle()
    val sheetOpen by viewModel.sheetOpen.collectAsStateWithLifecycle()

    var address by remember { mutableStateOf("") }

    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (com.hyperdm.app.BuildConfig.DEBUG && state.url.isBlank()) {
            com.hyperdm.app.FixtureServer.start(context)?.let { viewModel.openUrl(it) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = address.ifBlank { state.url },
                        onValueChange = { address = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search or enter address") },
                    )
                },
                navigationIcon = {
                    Row {
                        IconButton(onClick = { viewModel.goBack() }) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                        }
                        IconButton(onClick = { viewModel.goForward() }) {
                            Icon(Icons.Filled.ArrowForward, contentDescription = "Forward")
                        }
                        IconButton(onClick = { viewModel.reload() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.openSheet() }) {
                        Icon(
                            Icons.Filled.Download,
                            contentDescription = "Download (${sheetState.confirmedVideoCount})",
                        )
                    }
                    Text(
                        text = "Download (${sheetState.confirmedVideoCount})",
                        modifier = Modifier.padding(end = 12.dp).align(Alignment.CenterVertically),
                    )
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (videoReady) {
                VideoReadyBanner(
                    onOpenSheet = {
                        viewModel.openSheet()
                        viewModel.dismissVideoReady()
                    },
                    onDismiss = { viewModel.dismissVideoReady() },
                )
            }
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.title.ifBlank { state.url },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        val input = address.ifBlank { state.url }
                        viewModel.openUrl(normalize(input))
                        address = ""
                    }) {
                        Text("Go")
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { context ->
                        GeckoView(context).also { viewModel.attach(it) }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { viewModel.detach(it) },
                )
            }
        }
    }

    if (sheetOpen) {
        DownloadSheetContent(
            state = sheetState,
            saveForLaterSupported = false,
            revealed = revealed,
            onDismiss = { viewModel.closeSheet() },
            onSelectQuality = { videoId, qualityId -> viewModel.selectQuality(videoId, qualityId) },
            onDownloadNow = { videoId -> viewModel.downloadNow(videoId) },
            onSaveForLater = { videoId -> viewModel.saveForLater(videoId) },
            onReveal = { videoId, qualityId -> viewModel.revealUrl(videoId, qualityId) },
            onCopy = { videoId, qualityId -> viewModel.copyUrl(videoId, qualityId) },
            onHideReveal = { viewModel.clearReveal() },
        )
    }
}

private fun normalize(input: String): String = when {
    input.startsWith("http://") || input.startsWith("https://") -> input
    input.contains(' ') -> "https://www.google.com/search?q=${input.replace(' ', '+')}"
    input.contains('.') -> "https://$input"
    else -> "https://www.google.com/search?q=$input"
}