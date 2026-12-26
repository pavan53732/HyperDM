package com.hyperdm.app.features.browseractions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ReverseImageEngine(
    val id: String,
    val displayName: String,
    val urlTemplate: String,
)

/**
 * Reverse image search engines (2.6.22: Bing, Yandex, SauceNAO, TinEye and 3 more; 2.6.23:
 * dedicated Google Lens action). Pure URL builders are JVM-testable and never log URLs.
 */
object ReverseImageSearch {

    const val GOOGLE_LENS_ID = "google_lens"

    val engines: List<ReverseImageEngine> = listOf(
        ReverseImageEngine(GOOGLE_LENS_ID, "Google Lens", "https://lens.google.com/uploadbyurl?url=%s"),
        ReverseImageEngine("bing", "Bing", "https://www.bing.com/images/searchbyimage/upload?cbir=sbi&imgurl=%s"),
        ReverseImageEngine("yandex", "Yandex", "https://yandex.com/images/search?rpt=imageview&url=%s"),
        ReverseImageEngine("saucenao", "SauceNAO", "https://saucenao.com/search.php?url=%s"),
        ReverseImageEngine("tineye", "TinEye", "https://tineye.com/search?url=%s"),
        ReverseImageEngine("google", "Google Images", "https://www.google.com/searchbyimage?image_url=%s"),
        ReverseImageEngine("iqdb", "IQDB", "https://iqdb.org/?url=%s"),
    )

    fun isValidImageUrl(imageUrl: String?): Boolean {
        if (imageUrl.isNullOrBlank()) return false
        val uri = runCatching { URI(imageUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    fun encodeUrlParameter(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    /** URL for [engineId]; returns null when engine is unknown or [imageUrl] is not http(s). */
    fun searchUrl(engineId: String, imageUrl: String): String? {
        val trimmed = imageUrl.trim()
        if (!isValidImageUrl(trimmed)) return null
        val engine = engines.firstOrNull { it.id == engineId } ?: return null
        return engine.urlTemplate.replace("%s", encodeUrlParameter(trimmed))
    }

    /** Google Lens URL for "Open image in Google Lens" long-press action (2.6.23). */
    fun googleLensUrl(imageUrl: String): String? = searchUrl(GOOGLE_LENS_ID, imageUrl)

    /** Best-effort external launch for Google Lens / image search URLs. */
    fun openInExternalApp(context: Context, url: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun googleLensIntent(imageUrl: String): Intent? {
        val url = googleLensUrl(imageUrl) ?: return null
        return Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }
}

/** Launch helper used by long-press menus: opens Google Lens in the browser or an external app. */
fun openGoogleLensInBrowser(imageUrl: String, onOpenInApp: (String) -> Unit = {}): Boolean {
    val url = ReverseImageSearch.googleLensUrl(imageUrl) ?: return false
    onOpenInApp(url)
    return true
}

/**
 * Engine picker bottom sheet for reverse image search (foreground/background menus, homepage
 * image search, etc.). Selecting an engine invokes [onOpenUrl] with the fully encoded search URL.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReverseImageSearchSheet(
    imageUrl: String,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Filled.ImageSearch, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.wave9_reverse_image_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            HorizontalDivider()
            ReverseImageSearch.engines.forEach { engine ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable {
                            val url = ReverseImageSearch.searchUrl(engine.id, imageUrl)
                            onDismiss()
                            if (url != null) onOpenUrl(url)
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = engine.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (engine.id == ReverseImageSearch.GOOGLE_LENS_ID) {
                        Text(
                            text = stringResource(R.string.wave9_google_lens_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

fun tryExternalGoogleLens(context: Context, imageUrl: String): Boolean {
    val intent = ReverseImageSearch.googleLensIntent(imageUrl) ?: return false
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.wave9_no_browser_available, Toast.LENGTH_SHORT).show()
        false
    }
}
