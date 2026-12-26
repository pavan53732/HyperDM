package com.hyperdm.app.ui.theme

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hyperdm.app.R

/**
 * Handles `hyperdm://theme?tokens=...` share links (2.21.4, 2.21.17) and opens-with preview
 * confirmation before applying imported tokens. Never persists raw page URLs.
 */
class ThemeShareLinkActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = intent?.dataString
            ?: intent?.getStringExtra(Intent.EXTRA_TEXT)
        val decoded = raw?.let { CustomThemeCodec.decode(it) }
        setContent {
            HyperDMTheme {
                Dialog(onDismissRequest = { finish() }) {
                    Card {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 420.dp)
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (decoded != null) R.string.w10_share_link_title
                                    else R.string.w10_share_link_invalid_title,
                                ),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            if (decoded != null) {
                                TokenStripPreview(decoded)
                                Text(
                                    text = stringResource(R.string.w10_share_link_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                                ) {
                                    OutlinedButton(
                                        onClick = { finish() },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.w10_cancel))
                                    }
                                    Button(
                                        onClick = {
                                            ThemeSettingsStore.of(applicationContext)
                                                .setTokens(decoded)
                                            ThemeSettingsStore.of(applicationContext)
                                                .setCustomThemeEnabled(true)
                                            finish()
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.w10_apply_theme))
                                    }
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.w10_share_link_invalid_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                OutlinedButton(
                                    onClick = { finish() },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.w10_close))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TokenStripPreview(tokens: CustomThemeTokens) {
    val swatches = listOf(
        tokens.toolbar,
        tokens.fab,
        tokens.progressFinished,
        tokens.progressPaused,
        tokens.progressStopped,
        tokens.currentTabSelection,
        tokens.addressBarInnerBackground,
        tokens.navigationBar,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (color in swatches) {
            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 40.dp)
                    .background(Color(color))
                    .border(1.dp, MaterialTheme.colorScheme.outline),
            )
        }
    }
}
