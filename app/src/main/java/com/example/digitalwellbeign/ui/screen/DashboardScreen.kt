package com.example.digitalwellbeign.ui.screen

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.digitalwellbeign.data.local.BatchValidationResult
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.ManualInterestValidator
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.parser.InterestCompactor
import com.example.digitalwellbeign.data.telemetry.ActiveSessionTracker
import com.example.digitalwellbeign.data.telemetry.InterventionPhase
import com.example.digitalwellbeign.ui.components.InterestEditorSection
import com.example.digitalwellbeign.ui.viewmodel.ImportUiState
import com.example.digitalwellbeign.ui.viewmodel.InterventionStats
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel
import com.example.digitalwellbeign.ui.viewmodel.PhraseGenerationStatus
import com.example.digitalwellbeign.ui.viewmodel.PhrasePoolCounts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val PENDING_ACTION_NONE = "NONE"
private const val PENDING_ACTION_START = "START"
private const val PENDING_ACTION_LAUNCH = "LAUNCH"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    onFinishActivity: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    var scrollToTopJob by remember { mutableStateOf<Job?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val interests by viewModel.interests.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val exportRequestStatus by viewModel.exportRequestStatus.collectAsStateWithLifecycle()
    val downloadTreeUri by viewModel.downloadTreeUri.collectAsStateWithLifecycle()
    val autoScanMessage by viewModel.autoScanMessage.collectAsStateWithLifecycle()
    val isImportBusy by viewModel.isImportBusy.collectAsStateWithLifecycle()

    val macroInterests = remember(interests) {
        interests.filter {
            it.category != InterestCompactor.CATEGORY_LOCATION &&
                it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
        }
    }

    // Stato Telemetria
    val hasUsagePermission by viewModel.hasUsagePermission.collectAsStateWithLifecycle()
    val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsStateWithLifecycle()
    val isServiceRunning by viewModel.isServiceRunning.collectAsStateWithLifecycle()
    val activePackage by viewModel.activePackage.collectAsStateWithLifecycle()
    val activeSessionDurationSec by viewModel.activeSessionDurationSec.collectAsStateWithLifecycle()

    // Stato Protezione Scorrimento
    val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
    val scrollCountInSession by viewModel.scrollCountInSession.collectAsStateWithLifecycle()
    val activeClickCountInSession by viewModel.activeClickCountInSession.collectAsStateWithLifecycle()
    val averageDwellTimeMs by viewModel.averageDwellTimeMs.collectAsStateWithLifecycle()
    val isPassiveScrolling by viewModel.isPassiveScrolling.collectAsStateWithLifecycle()
    val weightedScrollScore by viewModel.weightedScrollScore.collectAsStateWithLifecycle()
    val preAlertThreshold by viewModel.preAlertThreshold.collectAsStateWithLifecycle()
    val interventionThreshold by viewModel.interventionThreshold.collectAsStateWithLifecycle()
    val interventionPhase by viewModel.interventionPhase.collectAsStateWithLifecycle()
    val forceDashboardMode by viewModel.forceDashboardMode.collectAsStateWithLifecycle()

    // Stato Frasi di Riflessione AI
    val hasUserByokKey by viewModel.hasUserByokKey.collectAsStateWithLifecycle()
    val isGeminiConfigured by viewModel.isGeminiConfigured.collectAsStateWithLifecycle()
    val phrasePoolCounts by viewModel.phrasePoolCounts.collectAsStateWithLifecycle()
    val interventionStats by viewModel.interventionStats.collectAsStateWithLifecycle()
    val phraseGenerationStatus by viewModel.phraseGenerationStatus.collectAsStateWithLifecycle()

    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importGdprZip(uri)
        }
    }

    val openTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.setDownloadTreeUri(context, uri)
            viewModel.scanAndAutoImportZip(context)
        }
    }

    var pendingNotificationAction by rememberSaveable { mutableStateOf(PENDING_ACTION_NONE) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
        when (pendingNotificationAction) {
            PENDING_ACTION_START -> {
                pendingNotificationAction = PENDING_ACTION_NONE
                viewModel.startProxyMonitoring(context)
            }
            PENDING_ACTION_LAUNCH -> {
                pendingNotificationAction = PENDING_ACTION_NONE
                viewModel.launchInstagramAndExit(context, onFinishActivity)
            }
            else -> {
                pendingNotificationAction = PENDING_ACTION_NONE
            }
        }
    }

    val usageSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    fun requestMonitoringOrLaunch(launchInstagramAfter: Boolean) {
        if (!hasUsagePermission) {
            usageSettingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            pendingNotificationAction = if (launchInstagramAfter) {
                PENDING_ACTION_LAUNCH
            } else {
                PENDING_ACTION_START
            }
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (launchInstagramAfter) {
            viewModel.launchInstagramAndExit(context, onFinishActivity)
        } else {
            viewModel.startProxyMonitoring(context)
        }
    }

    fun launchZipPicker() {
        zipPickerLauncher.launch(
            arrayOf(
                "application/zip",
                "application/x-zip-compressed",
                "application/octet-stream"
            )
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "InstaWell",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            if (scrollState.value > 0) {
                                scrollToTopJob?.cancel()
                                scrollToTopJob = coroutineScope.launch {
                                    val durationMs = (scrollState.value / 5).coerceIn(300, 650)
                                    scrollState.animateScrollTo(
                                        value = 0,
                                        animationSpec = tween(
                                            durationMillis = durationMs,
                                            easing = FastOutSlowInEasing
                                        )
                                    )
                                }
                            }
                        }
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Banner condizionale attesa archivio Instagram
            if (exportRequestStatus == ExportRequestStatus.WAITING_EMAIL) {
                WaitingZipBanner(
                    downloadTreeUri = downloadTreeUri,
                    autoScanMessage = autoScanMessage,
                    isImportBusy = isImportBusy,
                    onAutoScanClick = {
                        if (downloadTreeUri.isNullOrBlank()) {
                            openTreeLauncher.launch(null)
                        } else {
                            viewModel.scanAndAutoImportZip(context)
                        }
                    },
                    onImportZipClick = { launchZipPicker() }
                )
            }

            // Card 1: Controllo Instagram
            InstagramControlCard(
                isServiceRunning = isServiceRunning,
                forceDashboardMode = forceDashboardMode,
                onStartMonitoring = { requestMonitoringOrLaunch(launchInstagramAfter = false) },
                onStopMonitoring = { viewModel.stopMonitoringService(context) },
                onLaunchInstagram = { requestMonitoringOrLaunch(launchInstagramAfter = true) },
                onReenableAutoLaunch = { viewModel.setForceDashboardMode(false) }
            )

            // Card 2: Protezione Scorrimento
            ScrollProtectionCard(
                isAccessibilityEnabled = isAccessibilityEnabled,
                activePackage = activePackage,
                scrollCountInSession = scrollCountInSession,
                activeClickCountInSession = activeClickCountInSession,
                averageDwellTimeMs = averageDwellTimeMs,
                isPassiveScrolling = isPassiveScrolling,
                weightedScrollScore = weightedScrollScore,
                preAlertThreshold = preAlertThreshold,
                interventionThreshold = interventionThreshold,
                interventionPhase = interventionPhase,
                onEnableAccessibility = {
                    accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onThresholdsCommitted = { pre, inter ->
                    viewModel.setThresholds(pre, inter)
                }
            )

            // Card 3: I tuoi interessi (accorpata con sezione espandibile e dialogo conferma)
            InterestsCard(
                interests = interests,
                macroInterests = macroInterests,
                exportRequestStatus = exportRequestStatus,
                importState = importState,
                isImportBusy = isImportBusy,
                isGeminiConfigured = isGeminiConfigured,
                onImportZipClick = { launchZipPicker() },
                onResetImportState = { viewModel.resetImportState() },
                onSaveMacroInterests = { updated -> viewModel.saveMacroInterests(updated) },
                onClearInterests = { viewModel.clearInterests() }
            )

            // Card 4: Attività sulle app
            AppActivityCard(
                hasUsagePermission = hasUsagePermission,
                hasNotificationPermission = hasNotificationPermission,
                isServiceRunning = isServiceRunning,
                activePackage = activePackage,
                activeSessionDurationSec = activeSessionDurationSec,
                onGrantUsagePermission = {
                    usageSettingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                },
                onRequestNotificationPermission = {
                    pendingNotificationAction = PENDING_ACTION_NONE
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
                onOpenNotificationSettings = {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    context.startActivity(intent)
                }
            )

            // Card 5: Frasi di Riflessione (AI)
            ReflectionAiCard(
                hasUserByokKey = hasUserByokKey,
                isGeminiConfigured = isGeminiConfigured,
                hasInterests = interests.isNotEmpty(),
                phrasePoolCounts = phrasePoolCounts,
                interventionStats = interventionStats,
                phraseGenerationStatus = phraseGenerationStatus,
                onSaveApiKey = { key -> viewModel.saveGeminiApiKey(key) },
                onClearApiKey = { viewModel.clearGeminiApiKey() },
                onRefreshPhrases = { viewModel.triggerPhraseRefresh() }
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DashboardCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content
        )
    }
}

@Composable
private fun StatusBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun WaitingZipBanner(
    downloadTreeUri: String?,
    autoScanMessage: String?,
    isImportBusy: Boolean,
    onAutoScanClick: () -> Unit,
    onImportZipClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Interessi temporanei attivi",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = "Appena ricevi l'archivio da Instagram via email, importalo qui per usare i tuoi interessi reali.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            if (!autoScanMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = autoScanMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAutoScanClick,
                    enabled = !isImportBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (downloadTreeUri.isNullOrBlank()) "Abilita ricerca automatica" else "Cerca archivio",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Button(
                    onClick = onImportZipClick,
                    enabled = !isImportBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Importa archivio (.zip)", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun InstagramControlCard(
    isServiceRunning: Boolean,
    forceDashboardMode: Boolean,
    onStartMonitoring: () -> Unit,
    onStopMonitoring: () -> Unit,
    onLaunchInstagram: () -> Unit,
    onReenableAutoLaunch: () -> Unit
) {
    DashboardCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Controllo Instagram",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            StatusBadge(
                text = if (isServiceRunning) "Monitoraggio attivo" else "Monitoraggio inattivo",
                containerColor = if (isServiceRunning) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (isServiceRunning) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Avvia il monitoraggio in background oppure apri direttamente Instagram.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onLaunchInstagram,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "Apri Instagram",
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (isServiceRunning) {
                FilledTonalButton(
                    onClick = onStopMonitoring,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Ferma monitoraggio",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onStartMonitoring,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Avvia monitoraggio",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (forceDashboardMode) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onReenableAutoLaunch,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Riattiva apertura automatica di Instagram",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun ScrollProtectionCard(
    isAccessibilityEnabled: Boolean,
    activePackage: String?,
    scrollCountInSession: Int,
    activeClickCountInSession: Int,
    averageDwellTimeMs: Long,
    isPassiveScrolling: Boolean,
    weightedScrollScore: Double,
    preAlertThreshold: Int,
    interventionThreshold: Int,
    interventionPhase: InterventionPhase,
    onEnableAccessibility: () -> Unit,
    onThresholdsCommitted: (Int, Int) -> Unit
) {
    DashboardCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Protezione Scorrimento",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            StatusBadge(
                text = if (isAccessibilityEnabled) "Accessibilità attiva" else "Accessibilità da attivare",
                containerColor = if (isAccessibilityEnabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
                contentColor = if (isAccessibilityEnabled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                }
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Analizza il ritmo di scorrimento su Instagram per riconoscere l'uso automatico.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!isAccessibilityEnabled) {
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onEnableAccessibility,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Abilita servizio di accessibilità")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Banner principale stato doomscrolling
        val doomContainer = if (isPassiveScrolling) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        }
        val doomContent = if (isPassiveScrolling) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = doomContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (isPassiveScrolling) {
                        "Scorrimento passivo rilevato"
                    } else {
                        "Nessuno scorrimento passivo rilevato"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = doomContent
                )
                if (isPassiveScrolling) {
                    Text(
                        text = "Scorrimento rapido prolungato con poche interazioni.",
                        style = MaterialTheme.typography.bodySmall,
                        color = doomContent
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = if (activePackage != null) "Sessione in corso" else "Ultima sessione",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))

        val formattedDwell = if (averageDwellTimeMs > 0L) {
            String.format(Locale.ITALIAN, "%.1f s", averageDwellTimeMs / 1000.0)
        } else {
            "-"
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricTile(
                value = "$scrollCountInSession",
                label = "Scorrimenti",
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                value = "$activeClickCountInSession",
                label = "Interazioni",
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                value = formattedDwell,
                label = "Tempo medio",
                modifier = Modifier.weight(1.15f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        val (phaseLabel, phaseBg, phaseFg) = when (interventionPhase) {
            InterventionPhase.NONE -> Triple(
                "Normale",
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer
            )
            InterventionPhase.PRE_ALERT -> Triple(
                "Pre-allerta",
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer
            )
            InterventionPhase.INTERVENTION -> Triple(
                "Intervento",
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = phaseBg
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Indice di scorrimento: ${String.format(Locale.ITALIAN, "%.1f", weightedScrollScore)} / $interventionThreshold",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = phaseFg
                )
                Text(
                    text = phaseLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = phaseFg
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(12.dp))

        var draftPre by remember(preAlertThreshold, interventionThreshold) {
            mutableStateOf(preAlertThreshold)
        }
        var draftInter by remember(preAlertThreshold, interventionThreshold) {
            mutableStateOf(interventionThreshold)
        }

        ThresholdControlRow(
            label = "Soglia pre-allerta",
            value = draftPre,
            min = ActiveSessionTracker.MIN_PRE_ALERT,
            max = ActiveSessionTracker.MAX_PRE_ALERT,
            onSliderChange = { proposed ->
                val (newPre, newInter) = ActiveSessionTracker.adjustPreAlertThreshold(
                    currentPre = draftPre,
                    currentInter = draftInter,
                    newPre = proposed
                )
                draftPre = newPre
                draftInter = newInter
            },
            onSliderFinished = {
                onThresholdsCommitted(draftPre, draftInter)
            },
            onStepChange = { delta ->
                val (newPre, newInter) = ActiveSessionTracker.adjustPreAlertThreshold(
                    currentPre = draftPre,
                    currentInter = draftInter,
                    newPre = draftPre + delta
                )
                draftPre = newPre
                draftInter = newInter
                onThresholdsCommitted(newPre, newInter)
            }
        )

        Spacer(modifier = Modifier.height(10.dp))

        ThresholdControlRow(
            label = "Soglia intervento",
            value = draftInter,
            min = ActiveSessionTracker.MIN_INTERVENTION,
            max = ActiveSessionTracker.MAX_INTERVENTION,
            onSliderChange = { proposed ->
                val (newPre, newInter) = ActiveSessionTracker.adjustInterventionThreshold(
                    currentPre = draftPre,
                    currentInter = draftInter,
                    newInter = proposed
                )
                draftPre = newPre
                draftInter = newInter
            },
            onSliderFinished = {
                onThresholdsCommitted(draftPre, draftInter)
            },
            onStepChange = { delta ->
                val (newPre, newInter) = ActiveSessionTracker.adjustInterventionThreshold(
                    currentPre = draftPre,
                    currentInter = draftInter,
                    newInter = draftInter + delta
                )
                draftPre = newPre
                draftInter = newInter
                onThresholdsCommitted(newPre, newInter)
            }
        )

        Spacer(modifier = Modifier.height(8.dp))
        val fastDwellFormatted = remember {
            String.format(Locale.ITALIAN, "%.1f", ActiveSessionTracker.FAST_DWELL_MS / 1000.0)
        }
        Text(
            text = "Le soglie usano un punteggio pesato (stacco minimo ${ActiveSessionTracker.MIN_THRESHOLD_GAP}): gli scorrimenti rapidi (<$fastDwellFormatted s) valgono 1 punto, mentre fermarsi a leggere riduce o azzera il peso.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MetricTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ThresholdControlRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    onSliderChange: (Int) -> Unit,
    onSliderFinished: () -> Unit,
    onStepChange: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "$value",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedIconButton(
                onClick = { onStepChange(-1) },
                enabled = value > min,
                modifier = Modifier.size(48.dp)
            ) {
                Text(
                    text = "−",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Slider(
                value = value.toFloat(),
                onValueChange = { onSliderChange(it.roundToInt()) },
                onValueChangeFinished = onSliderFinished,
                valueRange = min.toFloat()..max.toFloat(),
                steps = 0,
                modifier = Modifier.weight(1f)
            )

            OutlinedIconButton(
                onClick = { onStepChange(1) },
                enabled = value < max,
                modifier = Modifier.size(48.dp)
            ) {
                Text(
                    text = "+",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun InterestsCard(
    interests: List<UserInterestEntity>,
    macroInterests: List<UserInterestEntity>,
    exportRequestStatus: ExportRequestStatus,
    importState: ImportUiState,
    isImportBusy: Boolean,
    isGeminiConfigured: Boolean,
    onImportZipClick: () -> Unit,
    onResetImportState: () -> Unit,
    onSaveMacroInterests: (List<String>) -> BatchValidationResult,
    onClearInterests: () -> Unit
) {
    var isInterestsExpanded by rememberSaveable { mutableStateOf(false) }
    var isEditingInterests by remember { mutableStateOf(false) }
    var showClearInterestsDialog by rememberSaveable { mutableStateOf(false) }

    val locale = Locale.getDefault()
    val dateFormatter = remember(locale) {
        SimpleDateFormat("dd/MM/yyyy", locale)
    }

    if (showClearInterestsDialog) {
        AlertDialog(
            onDismissRequest = { showClearInterestsDialog = false },
            title = { Text("Eliminare tutti gli interessi?") },
            text = {
                Text("Verranno eliminati tutti gli interessi salvati e le frasi personalizzate. Dovrai configurarli di nuovo.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearInterestsDialog = false
                        isEditingInterests = false
                        isInterestsExpanded = false
                        onClearInterests()
                    },
                    enabled = !isImportBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Elimina")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearInterestsDialog = false }) {
                    Text("Annulla")
                }
            }
        )
    }

    DashboardCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "I tuoi interessi",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (interests.isNotEmpty()) {
                val isTemporary = exportRequestStatus == ExportRequestStatus.WAITING_EMAIL
                StatusBadge(
                    text = if (isTemporary) "Temporanei" else "Da Instagram",
                    containerColor = if (isTemporary) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = if (isTemporary) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (isGeminiConfigured) {
                "Archivio, luoghi e statistiche restano sul telefono. Per generare le frasi vengono inviati solo gli argomenti principali."
            } else {
                "Tutti i dati restano salvati solo sul dispositivo."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "${interests.size}",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = " interessi salvati",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 6.dp, bottom = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = onImportZipClick,
            enabled = !isImportBusy && importState !is ImportUiState.Loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (importState is ImportUiState.Loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Importazione in corso...")
            } else {
                Text("Importa archivio Instagram (.zip)")
            }
        }

        when (val state = importState) {
            is ImportUiState.Idle,
            is ImportUiState.ArchiveTooLarge -> {}
            is ImportUiState.Loading -> {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Analisi archivio in corso...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            is ImportUiState.Success -> {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Importati ${state.importedCount} interessi dall'archivio",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "✕",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clickable { onResetImportState() }
                        )
                    }
                }
            }
            is ImportUiState.Error -> {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Errore: ${state.message}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "✕",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clickable { onResetImportState() }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (interests.isEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Nessun interesse salvato. Completa la configurazione iniziale o importa l'archivio Instagram (.zip).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable {
                        val next = !isInterestsExpanded
                        isInterestsExpanded = next
                        if (!next) {
                            isEditingInterests = false
                        }
                    }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isInterestsExpanded) {
                        "Nascondi interessi (${interests.size})"
                    } else {
                        "Mostra interessi (${interests.size})"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = if (isInterestsExpanded) "▴" else "▾",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = isInterestsExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (macroInterests.isNotEmpty() && exportRequestStatus != ExportRequestStatus.NOT_REQUESTED) {
                        OutlinedButton(
                            onClick = { isEditingInterests = !isEditingInterests },
                            enabled = !isImportBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (isEditingInterests) "Chiudi modifica" else "Modifica interessi",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    if (isEditingInterests && macroInterests.isNotEmpty()) {
                        val editMaxCount = if (exportRequestStatus == ExportRequestStatus.COMPLETED) {
                            InterestCompactor.MAX_MACRO_INTERESTS
                        } else {
                            ManualInterestValidator.MAX_MANUAL_INTERESTS
                        }
                        val editNotice = if (macroInterests.size < ManualInterestValidator.MIN_INTERESTS) {
                            "Aggiungi almeno ${ManualInterestValidator.MIN_INTERESTS - macroInterests.size} interesse per salvare. Al salvataggio verranno aggiornate le frasi."
                        } else {
                            "Modifica i tuoi argomenti principali (eventuali luoghi salvati restano invariati). Al salvataggio verranno aggiornate le frasi."
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            InterestEditorSection(
                                initialTopics = macroInterests.map { it.topic },
                                minCount = ManualInterestValidator.MIN_INTERESTS,
                                maxCount = editMaxCount,
                                showCuratedSuggestions = false,
                                saveButtonLabel = "Salva modifiche",
                                requireChanges = true,
                                enabled = !isImportBusy,
                                helperNotice = editNotice,
                                onCancel = { isEditingInterests = false },
                                onSave = { updated ->
                                    val result = onSaveMacroInterests(updated)
                                    if (result is BatchValidationResult.Valid) {
                                        isEditingInterests = false
                                    }
                                    result
                                },
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        interests.forEachIndexed { index, item ->
                            key(item.id) {
                                InterestRowItem(
                                    item = item,
                                    formattedDate = dateFormatter.format(Date(item.extractedAt))
                                )
                                if (index < interests.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        TextButton(
            onClick = { showClearInterestsDialog = true },
            enabled = !isImportBusy && (interests.isNotEmpty() || exportRequestStatus != ExportRequestStatus.NOT_REQUESTED),
            colors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            ),
            modifier = Modifier.align(Alignment.End)
        ) {
            Text(
                text = "Elimina tutti gli interessi",
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun InterestRowItem(
    item: UserInterestEntity,
    formattedDate: String,
    modifier: Modifier = Modifier
) {
    val isMacro = item.category == InterestCompactor.CATEGORY_MACRO_INTEREST
    val badgeBg = if (isMacro) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val badgeFg = if (isMacro) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.topic,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusBadge(
                text = item.category,
                containerColor = badgeBg,
                contentColor = badgeFg
            )
        }
    }
}

@Composable
private fun AppActivityCard(
    hasUsagePermission: Boolean,
    hasNotificationPermission: Boolean,
    isServiceRunning: Boolean,
    activePackage: String?,
    activeSessionDurationSec: Long,
    onGrantUsagePermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit
) {
    DashboardCard {
        Text(
            text = "Attività sulle app",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Rileva quando usi le app monitorate per misurare la durata delle sessioni.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!hasUsagePermission) {
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Permesso accesso dati di utilizzo richiesto",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Text(
                        text = "Concedi l'accesso nelle Impostazioni di sistema per rilevare quando apri un'app monitorata.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onGrantUsagePermission,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Concedi accesso dati di utilizzo")
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Permesso notifiche disattivato",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Text(
                        text = "Abilita le notifiche per mostrare lo stato del monitoraggio nella barra in alto.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onRequestNotificationPermission,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Consenti", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = onOpenNotificationSettings,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Impostazioni", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        if (hasUsagePermission) {
            Spacer(modifier = Modifier.height(12.dp))
            val isLive = activePackage != null
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (isLive) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isLive) "Sessione in corso" else "Nessuna app monitorata aperta",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (isLive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Text(
                            text = activePackage?.let { formatMonitoredAppName(it) }
                                ?: if (isServiceRunning) "In ascolto in background" else "Monitoraggio fermo",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isLive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    if (isLive) {
                        StatusBadge(
                            text = "${activeSessionDurationSec}s",
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReflectionAiCard(
    hasUserByokKey: Boolean,
    isGeminiConfigured: Boolean,
    hasInterests: Boolean,
    phrasePoolCounts: PhrasePoolCounts,
    interventionStats: InterventionStats,
    phraseGenerationStatus: PhraseGenerationStatus,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onRefreshPhrases: () -> Unit
) {
    var isByokExpanded by remember { mutableStateOf(false) }
    var apiKeyInput by remember { mutableStateOf("") }
    val isPhraseJobBusy = phraseGenerationStatus.isBusy

    val statusLabel = when {
        hasUserByokKey -> "Chiave personale attiva"
        isGeminiConfigured -> "Chiave attiva"
        else -> "Modalità offline"
    }
    val statusBg = if (isGeminiConfigured) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val statusFg = if (isGeminiConfigured) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }

    DashboardCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { isByokExpanded = !isByokExpanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isByokExpanded) "Frasi di Riflessione (AI) ▴" else "Frasi di Riflessione (AI) ▾",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Frasi pronte: ${phrasePoolCounts.day} giorno · ${phrasePoolCounts.night} sera · ${phrasePoolCounts.any} sempre",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusBadge(
                text = statusLabel,
                containerColor = statusBg,
                contentColor = statusFg
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (phraseGenerationStatus.hasFailed) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Generazione frasi non riuscita",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = "${phraseGenerationStatus.userFacingErrorMessage()} Verranno usate le frasi già salvate sul dispositivo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    if (isGeminiConfigured && hasInterests && !isPhraseJobBusy) {
                        OutlinedButton(
                            onClick = onRefreshPhrases,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text(
                                text = "Riprova ora",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        } else if (phraseGenerationStatus.isRetrying) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Text(
                    text = "Generazione frasi non riuscita (tentativo ${phraseGenerationStatus.runAttemptCount}). Nuovo tentativo automatico in corso...",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        Text(
            text = "Risultati degli avvisi: ${interventionStats.exitCount} uscite · ${interventionStats.continueCount} continua · ${interventionStats.externalDismissCount} chiusi",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        AnimatedVisibility(visible = isByokExpanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Se inserisci una chiave Gemini personale, vengono inviati solo gli argomenti principali per generare nuove frasi; i luoghi restano sul telefono.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Chiave API Gemini") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveApiKey(apiKeyInput)
                            apiKeyInput = ""
                        },
                        enabled = apiKeyInput.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Salva chiave")
                    }
                    OutlinedButton(
                        onClick = {
                            onClearApiKey()
                            apiKeyInput = ""
                        },
                        enabled = hasUserByokKey,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Rimuovi")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onRefreshPhrases,
                    enabled = isGeminiConfigured && hasInterests && !isPhraseJobBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isPhraseJobBusy) "Generazione frasi in corso..." else "Rigenera frasi")
                }
            }
        }
    }
}

private fun formatMonitoredAppName(packageName: String): String = when (packageName) {
    ActiveSessionTracker.INSTAGRAM_PACKAGE -> "Instagram"
    "com.android.chrome" -> "Chrome"
    "com.android.settings" -> "Impostazioni"
    else -> packageName
}
