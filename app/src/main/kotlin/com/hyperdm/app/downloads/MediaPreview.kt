package com.hyperdm.app.downloads

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.hyperdm.app.R
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetCandidate
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The in-memory description of a candidate the sheet is allowed to preview.
 *
 * [headers] are the authorized request headers (cookies, referrer, ...) already resolved by the
 * browser for the observed media request. They stay in memory and are never rendered or logged.
 *
 * [reusable] is the discovery layer's verdict on whether the URL can be requested again. Preview
 * is disabled for potentially single-use links and for signed links whose reusability is unknown.
 */
data class PreviewSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val reusable: Boolean = false,
)

/**
 * Pure preview policy. A candidate may be previewed only when it is confirmed, supported
 * (available, not live/DRM/unsupported), and the URL is reusable.
 */
fun previewAllowed(confirmed: Boolean, available: Boolean, reusable: Boolean): Boolean =
    confirmed && available && reusable

/** Convenience overload for the sheet's flat candidate contract. */
fun previewAllowed(candidate: SheetCandidate, reusable: Boolean): Boolean =
    previewAllowed(
        confirmed = candidate.confirmed,
        available = candidate.availability == SheetAvailability.AVAILABLE,
        reusable = reusable,
    )

/**
 * A Media3 [DataSource.Factory] that resolves every request through the shared [HttpClient], so
 * the authorized [RequestContext] and the client's per-redirect credential scoping apply to the
 * preview exactly as they do to probes and transfers. No cache is attached.
 */
class CoreHttpDataSourceFactory(
    private val client: HttpClient,
    private val context: RequestContext,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = CoreHttpDataSource(client, context)
}

/** Builds the :core-backed factory for [source]. The lead passes the shared HTTP client. */
fun previewDataSourceFactory(client: HttpClient, source: PreviewSource): DataSource.Factory =
    CoreHttpDataSourceFactory(
        client = client,
        context = RequestContext(url = source.url, headers = source.headers),
    )

/**
 * Streaming [DataSource] over [HttpClient.withTransferResponse].
 *
 * The response is opened on an IO coroutine so redirects and header scoping are handled by
 * [HttpClient]; the body stream is then read synchronously by Media3's loader thread. Closing the
 * data source cancels the call and closes the stream, which ends the preview request.
 */
class CoreHttpDataSource(
    private val client: HttpClient,
    private val requestContext: RequestContext,
) : DataSource {

    private val listeners = CopyOnWriteArrayList<TransferListener>()

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var response: Response? = null
    @Volatile private var stream: InputStream? = null
    @Volatile private var uri: Uri? = null
    @Volatile private var openedSpec: DataSpec? = null
    @Volatile private var skipRemaining: Long = 0
    @Volatile private var opened: Boolean = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    override fun getUri(): Uri? = uri

    override fun open(dataSpec: DataSpec): Long {
        close()
        // Manifests resolve into segment requests with their own URIs. Reuse the authorized
        // headers only within the original origin; never forward credentials elsewhere.
        val activeContext = contextFor(dataSpec)
            ?: throw IOException("Preview request outside the authorized origin")
        openedSpec = dataSpec
        uri = dataSpec.uri
        listeners.forEach { it.onTransferInitializing(this, dataSpec, true) }

        val position = dataSpec.position.coerceAtLeast(0)
        // A bounded range is only requested when both ends are known; otherwise the stream is
        // opened from the start and the leading bytes are skipped while reading.
        val rangeLength = dataSpec.length.takeIf { it > 0 && position > 0 }
        skipRemaining = if (rangeLength == null) position else 0

        val started = CompletableDeferred<Response>()
        val jobScope = CoroutineScope(Dispatchers.IO + Job())
        scope = jobScope
        jobScope.launch {
            try {
                client.withTransferResponse(
                    ctx = activeContext,
                    offset = if (rangeLength != null) position else 0,
                    rangeLength = rangeLength,
                ) { openedResponse ->
                    started.complete(openedResponse)
                    awaitCancellation()
                }
            } catch (cancelled: CancellationException) {
                started.completeExceptionally(cancelled)
                throw cancelled
            } catch (failure: Throwable) {
                started.completeExceptionally(failure)
            }
        }

        val openedResponse = try {
            runBlocking { started.await() }
        } catch (c: CancellationException) {
            close()
            throw c
        } catch (failure: Throwable) {
            close()
            throw (failure as? IOException) ?: IOException("Preview request failed", failure)
        }

        response = openedResponse
        val body = openedResponse.body
        val input = body?.byteStream()
        if (input == null) {
            close()
            throw IOException("Preview response has no body")
        }
        stream = input
        opened = true
        listeners.forEach { it.onTransferStart(this, dataSpec, true) }

        val contentLength = body?.contentLength() ?: -1L
        return when {
            contentLength >= 0 && rangeLength != null -> contentLength
            contentLength >= 0 -> (contentLength - position).coerceAtLeast(0)
            dataSpec.length >= 0 -> dataSpec.length
            else -> C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) return 0
        val input = stream ?: return C.RESULT_END_OF_INPUT
        if (skipRemaining > 0 && !skipPosition(input)) return C.RESULT_END_OF_INPUT
        val read = input.read(buffer, offset, readLength)
        if (read < 0) return C.RESULT_END_OF_INPUT
        openedSpec?.let { spec ->
            listeners.forEach { it.onBytesTransferred(this, spec, true, read) }
        }
        return read
    }

    override fun close() {
        val spec = openedSpec
        val wasOpened = opened
        opened = false
        scope?.cancel()
        scope = null
        runCatching { stream?.close() }
        stream = null
        runCatching { response?.close() }
        response = null
        skipRemaining = 0
        if (wasOpened && spec != null) {
            listeners.forEach { it.onTransferEnd(this, spec, true) }
        }
        openedSpec = null
    }

    private fun contextFor(dataSpec: DataSpec): RequestContext? {
        val requested = dataSpec.uri.toString()
        if (requested == requestContext.url) return requestContext
        val base = requestContext.url.toHttpUrlOrNull() ?: return null
        val target = requested.toHttpUrlOrNull() ?: return null
        val sameOrigin = base.scheme == target.scheme && base.host == target.host && base.port == target.port
        return if (sameOrigin) requestContext.copy(url = requested) else null
    }

    private fun skipPosition(input: InputStream): Boolean {
        val scratch = ByteArray(16 * 1024)
        while (skipRemaining > 0) {
            val want = minOf(skipRemaining, scratch.size.toLong()).toInt()
            val read = input.read(scratch, 0, want)
            if (read < 0) return false
            skipRemaining -= read
        }
        return true
    }
}

/**
 * Native media preview for the download sheet.
 *
 * The player exists only while this composable is in composition and is released on dispose, so
 * dismissing the sheet or changing the selected candidate stops the preview. Nothing is cached to
 * disk and no preview state is persisted. The caller supplies the [DataSource.Factory] (normally
 * the :core-backed [previewDataSourceFactory]); without one there is nothing to play from, so the
 * preview shows the unavailable state instead of creating its own HTTP client.
 */
@Composable
fun MediaPreview(
    source: PreviewSource,
    modifier: Modifier = Modifier,
    dataSourceFactory: DataSource.Factory? = null,
    onClose: () -> Unit = {},
) {
    if (!previewAllowed(confirmed = true, available = true, reusable = source.reusable)) {
        PreviewUnavailable(modifier = modifier, onClose = onClose)
        return
    }

    // :core owns the one shared HTTP client, so :app never builds a factory of its own here.
    // A caller without a factory gets the unavailable state, with no preview request made.
    if (dataSourceFactory == null) {
        PreviewUnavailable(modifier = modifier, onClose = onClose)
        return
    }

    val context = LocalContext.current
    val factory: DataSource.Factory = dataSourceFactory
    // Keyed on the source, not the factory: a factory built inline on each recomposition must
    // not restart the preview.
    val player = remember(source) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .build()
    }
    var unavailable by remember(player, source) { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                unavailable = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.stop()
            player.release()
        }
    }

    LaunchedEffect(player, source) {
        try {
            player.setMediaItem(MediaItem.fromUri(source.url))
            player.prepare()
        } catch (c: CancellationException) {
            // CancellationException is a RuntimeException: leaving the effect must not be
            // reported as an unsupported source.
            throw c
        } catch (failure: RuntimeException) {
            // An unsupported source type (for example a manifest whose module is not present)
            // returns control to the sheet instead of crashing the preview.
            player.stop()
            unavailable = true
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (unavailable) {
            Text(stringResource(R.string.sheet_preview_unavailable), style = MaterialTheme.typography.bodyMedium)
        } else {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = player
                        useController = true
                    }
                },
                modifier = Modifier.fillMaxWidth().height(200.dp),
                onRelease = { view -> view.player = null },
            )
        }
        TextButton(onClick = onClose) { Text(stringResource(R.string.sheet_close_preview)) }
    }
}

@Composable
private fun PreviewUnavailable(modifier: Modifier = Modifier, onClose: () -> Unit) {
    Column(
        modifier.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.sheet_preview_unavailable),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(R.string.sheet_preview_unavailable_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onClose) { Text(stringResource(R.string.sheet_close_action)) }
    }
}
