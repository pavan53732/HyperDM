package com.hyperdm.app.features.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.features.settings.SearchEngineCatalog
import com.hyperdm.app.features.settings.ThemeMode

/** Test tags used by UI tests to drive the onboarding flow. */
object OnboardingTestTags {
    const val PRIMARY_BUTTON = "onboarding_primary_button"
    const val BACK_BUTTON = "onboarding_back_button"
    const val SKIP_BUTTON = "onboarding_skip_button"
    const val CHOOSE_FOLDER_BUTTON = "onboarding_choose_folder_button"
    const val ALLOW_NOTIFICATIONS_BUTTON = "onboarding_allow_notifications_button"
    const val ALLOW_BATTERY_BUTTON = "onboarding_allow_battery_button"
}

/**
 * Stateful entry point: owns the platform launchers and forwards every user intent to
 * [OnboardingViewModel]. Navigation away is driven purely by [OnboardingUiState.isCompleted].
 */
@Composable
fun OnboardingRoute(
    viewModel: OnboardingViewModel = hiltViewModel(),
    onFinished: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.isCompleted) {
        if (state.isCompleted) onFinished()
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.selectCustomFolder(uri.toString())
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted: Boolean ->
        viewModel.onNotificationPermissionResult(granted)
    }

    // POST_NOTIFICATIONS only exists from API 33; below that the permission is implicit.
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            viewModel.onNotificationPermissionResult(true)
        }
    }

    // Re-sync with the real system state whenever the permissions step becomes visible,
    // so the cards stay honest if the user toggled something in Settings.
    LaunchedEffect(state.step) {
        if (state.step == OnboardingStep.PERMISSIONS) {
            viewModel.onNotificationPermissionResult(hasNotificationPermission(context))
            viewModel.onBatteryStatusChanged(isIgnoringBatteryOptimizations(context))
        }
    }

    OnboardingScreen(
        state = state,
        onNext = viewModel::nextStep,
        onBack = viewModel::previousStep,
        onSkip = viewModel::skipOnboarding,
        onComplete = viewModel::completeOnboarding,
        onChooseFolder = { folderPicker.launch(null) },
        onUseDefaultFolder = { viewModel.selectCustomFolder(null) },
        onRequestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.onNotificationPermissionResult(true)
            }
        },
        onRequestBatteryUnrestricted = { requestIgnoreBatteryOptimizations(context) },
        onSelectThemeMode = viewModel::selectThemeMode,
        onSelectSearchEngine = viewModel::selectSearchEngine,
        onSetStrictProtection = viewModel::setStrictProtection,
    )
}

/** Pure, previewable onboarding UI. Holds no platform dependencies. */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onComplete: () -> Unit,
    onChooseFolder: () -> Unit,
    onUseDefaultFolder: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectSearchEngine: (String) -> Unit,
    onSetStrictProtection: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLastStep = state.step == OnboardingStep.DEFAULTS

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            OnboardingTopBar(
                step = state.step,
                showSkip = !isLastStep,
                onSkip = onSkip,
            )
        },
        bottomBar = {
            OnboardingBottomBar(
                isLastStep = isLastStep,
                showBack = state.step != OnboardingStep.WELCOME,
                onBack = onBack,
                onPrimary = if (isLastStep) onComplete else onNext,
            )
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = state.step,
            transitionSpec = {
                val forward = targetState.ordinal >= initialState.ordinal
                val direction = if (forward) 1 else -1
                (slideInHorizontally(animationSpec = tween(300)) { width -> direction * width / 6 } +
                    fadeIn(animationSpec = tween(300))) togetherWith
                    (slideOutHorizontally(animationSpec = tween(300)) { width -> -direction * width / 6 } +
                        fadeOut(animationSpec = tween(200)))
            },
            label = "onboarding_step",
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) { step ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (step) {
                    OnboardingStep.WELCOME -> WelcomeStep()
                    OnboardingStep.STORAGE -> StorageStep(
                        selectedFolderLabel = folderLabel(state.destinationTreeUri),
                        onChooseFolder = onChooseFolder,
                        onUseDefaultFolder = onUseDefaultFolder,
                    )
                    OnboardingStep.PERMISSIONS -> PermissionsStep(
                        notificationsGranted = state.notificationGranted,
                        batteryUnrestricted = state.batteryUnrestricted,
                        onRequestNotifications = onRequestNotifications,
                        onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
                    )
                    OnboardingStep.DEFAULTS -> DefaultsStep(
                        themeMode = state.themeMode,
                        searchEngineId = state.searchEngineId,
                        strictProtection = state.strictProtection,
                        onSelectThemeMode = onSelectThemeMode,
                        onSelectSearchEngine = onSelectSearchEngine,
                        onSetStrictProtection = onSetStrictProtection,
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingTopBar(
    step: OnboardingStep,
    showSkip: Boolean,
    onSkip: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StepProgressIndicator(
                    currentIndex = step.ordinal,
                    stepCount = OnboardingStep.values().size,
                    modifier = Modifier.weight(1f),
                )
                if (showSkip) {
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = onSkip,
                        modifier = Modifier.testTag(OnboardingTestTags.SKIP_BUTTON),
                    ) {
                        Text(stringResource(R.string.onboarding_skip))
                    }
                }
            }
            Text(
                text = stringResource(
                    R.string.onboarding_step_progress,
                    step.ordinal + 1,
                    OnboardingStep.values().size,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StepProgressIndicator(
    currentIndex: Int,
    stepCount: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(stepCount) { index ->
            val active = index <= currentIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                    ),
            )
        }
    }
}

@Composable
private fun OnboardingBottomBar(
    isLastStep: Boolean,
    showBack: Boolean,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showBack) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(OnboardingTestTags.BACK_BUTTON),
                ) {
                    Text(stringResource(R.string.onboarding_back))
                }
            }
            Button(
                onClick = onPrimary,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag(OnboardingTestTags.PRIMARY_BUTTON),
            ) {
                Text(
                    stringResource(
                        if (isLastStep) R.string.onboarding_get_started else R.string.onboarding_next,
                    ),
                )
            }
        }
    }
}

@Composable
private fun WelcomeStep() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = stringResource(R.string.onboarding_logo_description),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(44.dp),
            )
        }
        Text(
            text = stringResource(R.string.onboarding_welcome_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.onboarding_welcome_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        FeatureCard(
            icon = Icons.Filled.Lock,
            title = stringResource(R.string.onboarding_feature_adfree_title),
            body = stringResource(R.string.onboarding_feature_adfree_body),
        )
        FeatureCard(
            icon = Icons.Filled.PlayArrow,
            title = stringResource(R.string.onboarding_feature_capture_title),
            body = stringResource(R.string.onboarding_feature_capture_body),
        )
        FeatureCard(
            icon = Icons.Filled.Home,
            title = stringResource(R.string.onboarding_feature_downloads_title),
            body = stringResource(R.string.onboarding_feature_downloads_body),
        )
    }
}

@Composable
private fun StorageStep(
    selectedFolderLabel: String?,
    onChooseFolder: () -> Unit,
    onUseDefaultFolder: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StepHeader(
            title = stringResource(R.string.onboarding_storage_title),
            subtitle = stringResource(R.string.onboarding_storage_subtitle),
        )
        SettingCard(
            icon = Icons.Filled.Home,
            title = stringResource(R.string.onboarding_storage_default_title),
            body = selectedFolderLabel
                ?: stringResource(R.string.onboarding_storage_default_body),
        )
        Button(
            onClick = onChooseFolder,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(OnboardingTestTags.CHOOSE_FOLDER_BUTTON),
        ) {
            Text(stringResource(R.string.onboarding_choose_folder))
        }
        if (selectedFolderLabel != null) {
            TextButton(
                onClick = onUseDefaultFolder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.onboarding_use_default_folder))
            }
        }
    }
}

@Composable
private fun PermissionsStep(
    notificationsGranted: Boolean,
    batteryUnrestricted: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StepHeader(
            title = stringResource(R.string.onboarding_permissions_title),
            subtitle = stringResource(R.string.onboarding_permissions_subtitle),
        )
        PermissionCard(
            icon = Icons.Filled.Notifications,
            title = stringResource(R.string.onboarding_notifications_title),
            body = stringResource(R.string.onboarding_notifications_body),
            granted = notificationsGranted,
            actionLabel = stringResource(R.string.onboarding_notifications_allow),
            actionTestTag = OnboardingTestTags.ALLOW_NOTIFICATIONS_BUTTON,
            onAction = onRequestNotifications,
        )
        PermissionCard(
            icon = Icons.Filled.Warning,
            title = stringResource(R.string.onboarding_battery_title),
            body = stringResource(R.string.onboarding_battery_body),
            granted = batteryUnrestricted,
            actionLabel = stringResource(R.string.onboarding_battery_allow),
            actionTestTag = OnboardingTestTags.ALLOW_BATTERY_BUTTON,
            onAction = onRequestBatteryUnrestricted,
            badge = stringResource(R.string.onboarding_optional),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DefaultsStep(
    themeMode: ThemeMode,
    searchEngineId: String,
    strictProtection: Boolean,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectSearchEngine: (String) -> Unit,
    onSetStrictProtection: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StepHeader(
            title = stringResource(R.string.onboarding_defaults_title),
            subtitle = stringResource(R.string.onboarding_defaults_subtitle),
        )

        Text(
            text = stringResource(R.string.onboarding_theme_title),
            style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.values().forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onSelectThemeMode(mode) },
                    label = { Text(stringResource(mode.labelRes())) },
                )
            }
        }

        Text(
            text = stringResource(R.string.onboarding_search_engine_title),
            style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchEngineCatalog.engines.forEach { engine ->
                FilterChip(
                    selected = searchEngineId == engine.id,
                    onClick = { onSelectSearchEngine(engine.id) },
                    label = { Text(engine.displayName) },
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.onboarding_strict_protection_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.onboarding_strict_protection_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = strictProtection,
                    onCheckedChange = onSetStrictProtection,
                )
            }
        }
    }
}

@Composable
private fun StepHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FeatureCard(icon: ImageVector, title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingCard(icon: ImageVector, title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    title: String,
    body: String,
    granted: Boolean,
    actionLabel: String,
    actionTestTag: String,
    onAction: () -> Unit,
    badge: String? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (badge != null) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (granted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.onboarding_granted),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(actionTestTag),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

private fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.onboarding_theme_system
    ThemeMode.LIGHT -> R.string.onboarding_theme_light
    ThemeMode.DARK -> R.string.onboarding_theme_dark
}

/**
 * Best-effort human readable label for a SAF tree URI, e.g.
 * `content://…/tree/primary%3ADownload` -> `Download`. Returns null when no custom
 * folder has been chosen, so the UI can fall back to the default-folder copy.
 */
private fun folderLabel(uri: String?): String? {
    if (uri.isNullOrBlank()) return null
    val decoded = runCatching { Uri.decode(uri) }.getOrNull() ?: uri
    val segments = decoded.trimEnd('/').split('/')
    val treeIndex = segments.indexOf("tree")
    val raw = if (treeIndex >= 0 && treeIndex + 1 < segments.size) {
        segments[treeIndex + 1]
    } else {
        segments.lastOrNull().orEmpty()
    }
    val name = raw.substringAfterLast(':')
    return name.ifBlank { raw }.ifBlank { null }
}

private fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return false
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(direct) }
        .onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
}
