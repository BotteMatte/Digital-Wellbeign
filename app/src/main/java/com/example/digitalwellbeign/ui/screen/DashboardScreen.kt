package com.example.digitalwellbeign.ui.screen

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.digitalwellbeign.BuildConfig
import com.example.digitalwellbeign.data.local.BatchValidationResult
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.ManualInterestValidator
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.parser.InterestCompactor
import com.example.digitalwellbeign.data.telemetry.InterventionPhase
import com.example.digitalwellbeign.ui.components.InterestEditorSection
import com.example.digitalwellbeign.ui.viewmodel.ImportUiState
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
    var isEditingInterests by remember { mutableStateOf(false) }

    // Stato Telemetria (Fase 3)
    val hasUsagePermission by viewModel.hasUsagePermission.collectAsStateWithLifecycle()
    val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsStateWithLifecycle()
    val isServiceRunning by viewModel.isServiceRunning.collectAsStateWithLifecycle()
    val activePackage by viewModel.activePackage.collectAsStateWithLifecycle()
    val activeSessionDurationSec by viewModel.activeSessionDurationSec.collectAsStateWithLifecycle()

    // Stato Scraper Dinamico, Soglie e Intervento (Fase 4 & Gatekeeper)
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

    // Stato Mind-Wandering AI (BYOK) & Telemetria Esiti
    val hasUserByokKey by viewModel.hasUserByokKey.collectAsStateWithLifecycle()
    val isGeminiConfigured by viewModel.isGeminiConfigured.collectAsStateWithLifecycle()
    val phrasePoolCounts by viewModel.phrasePoolCounts.collectAsStateWithLifecycle()
    val interventionStats by viewModel.interventionStats.collectAsStateWithLifecycle()
    val phraseGenerationStatus by viewModel.phraseGenerationStatus.collectAsStateWithLifecycle()

    // Launcher per impostazioni Servizi di Accessibilità
    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    // File picker per archivio GDPR (.zip)
    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importGdprZip(uri)
        }
    }

    // Autorizzazione cartella Download per Auto-Import
    val openTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.setDownloadTreeUri(context, uri)
            viewModel.scanAndAutoImportZip(context)
        }
    }

    // Launcher per il permesso notifiche su Android 13+
    var startMonitoringAfterNotificationResult by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
        if (startMonitoringAfterNotificationResult) {
            startMonitoringAfterNotificationResult = false
            viewModel.startProxyMonitoring(context)
        }
    }

    // Launcher per la schermata impostazioni accesso dati utilizzo
    val usageSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "Digital Wellbeing Research",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .offset(y = (-6).dp)
                            .clickable {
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
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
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
            // --- BANNER ATTESA ZIP GDPR (se in modalità senza ZIP) ---
            if (exportRequestStatus == ExportRequestStatus.WAITING_EMAIL) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = Color(0xFFE3F2FD)
                    ),
                    border = BorderStroke(1.dp, Color(0xFF1976D2))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "📦 Modalità senza ZIP Instagram",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0D47A1)
                        )
                        Text(
                            text = "Stai usando interessi temporanei. Appena ricevi lo ZIP da Meta, importalo qui per sostituire interessi e frasi con il tuo profilo Instagram.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF1565C0)
                        )
                        if (!autoScanMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = autoScanMessage ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (downloadTreeUri.isNullOrBlank()) {
                                        openTreeLauncher.launch(null)
                                    } else {
                                        viewModel.scanAndAutoImportZip(context)
                                    }
                                },
                                enabled = !isImportBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (downloadTreeUri.isNullOrBlank()) "Abilita Auto-Import" else "Cerca ZIP",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                            Button(
                                onClick = {
                                    zipPickerLauncher.launch(
                                        arrayOf(
                                            "application/zip",
                                            "application/x-zip-compressed",
                                            "application/octet-stream"
                                        )
                                    )
                                },
                                enabled = !isImportBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Importa ZIP", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // --- TOP BANNER: LANCIA INSTAGRAM ORA & STATO GATEKEEPER ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Proxy Gatekeeper Instagram",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Avvia il monitoraggio restando nella dashboard o lancia Instagram chiudendo l'app.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Riga con i due pulsanti a comportamento separato
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Pulsante 1: 'Avvia Proxy' (o Ferma Proxy) - Mantiene l'utente nella Dashboard
                            if (isServiceRunning) {
                                Button(
                                    onClick = { viewModel.stopMonitoringService(context) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "Ferma Proxy",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            } else {
                                Button(
                                    onClick = { viewModel.startProxyMonitoring(context) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "Avvia Proxy",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            // Pulsante 2: 'Lancia Instagram Ora' - Avvia il servizio ed esce subito verso Instagram
                            Button(
                                onClick = {
                                    viewModel.launchInstagramAndExit(context, onFinishActivity)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF2E7D32),
                                    contentColor = Color.White
                                ),
                                modifier = Modifier.weight(1.2f)
                            ) {
                                Text(
                                    text = "🚀 Lancia Instagram",
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        if (forceDashboardMode) {
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { viewModel.setForceDashboardMode(false) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Riattiva Auto-Lancio Proxy (1.5s)", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

            // --- CARD 1: ARCHIVIO LOCALE GDPR ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Archivio Locale Interessi",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (interests.isNotEmpty()) {
                                val isTemporary = exportRequestStatus == ExportRequestStatus.WAITING_EMAIL
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isTemporary) Color(0xFFE3F2FD) else Color(0xFFE8F5E9)
                                ) {
                                    Text(
                                        text = if (isTemporary) "Temporanei" else "Profilo GDPR",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isTemporary) Color(0xFF0D47A1) else Color(0xFF2E7D32),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (isGeminiConfigured) {
                                "Archivio GDPR, luoghi e telemetria restano in Room locale; solo i macro-interessi vengono inviati a Gemini (BYOK) per generare le frasi."
                            } else {
                                "Tutti i dati risiedono esclusivamente nel database Room locale del dispositivo."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = "${interests.size}",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = " interessi salvati",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(start = 6.dp, bottom = 4.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Azione primaria: importazione archivio ZIP (GDPR)
                        Button(
                            onClick = {
                                zipPickerLauncher.launch(
                                    arrayOf(
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream"
                                    )
                                )
                            },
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
                                Text("Importa Archivio ZIP (GDPR)")
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Azione secondaria distruttiva: svuota database
                        OutlinedButton(
                            onClick = {
                                isEditingInterests = false
                                viewModel.clearInterests()
                            },
                            enabled = !isImportBusy && (interests.isNotEmpty() || exportRequestStatus != ExportRequestStatus.NOT_REQUESTED),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Svuota Database",
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        // Banner stato importazione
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
                                            text = "Analisi archivio ZIP in corso...",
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
                                    color = Color(0xFFE8F5E9),
                                    border = BorderStroke(1.dp, Color(0xFF81C784))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "✓ Importati ${state.importedCount} interessi dall'archivio",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = Color(0xFF2E7D32),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "✕",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF2E7D32),
                                            modifier = Modifier
                                                .padding(start = 8.dp)
                                                .clickable { viewModel.resetImportState() }
                                        )
                                    }
                                }
                            }
                            is ImportUiState.Error -> {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFFFFEBEE),
                                    border = BorderStroke(1.dp, Color(0xFFE57373))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "✕ Errore: ${state.message}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = Color(0xFFC62828),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "✕",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFC62828),
                                            modifier = Modifier
                                                .padding(start = 8.dp)
                                                .clickable { viewModel.resetImportState() }
                                        )
                                    }
                                }
                            }
                        }

                        if (BuildConfig.DEBUG) {
                            Spacer(modifier = Modifier.height(10.dp))

                            // Pulsante di debug per testare subito la notifica del promemoria WorkManager
                            OutlinedButton(
                                onClick = { viewModel.triggerReminderDebug(context) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("🔔 Test Notifica Promemoria ZIP (WorkManager)")
                            }
                        }
                    }
                }

            // --- CARD 2: TELEMETRIA UTILIZZO (UsageStats) ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = "Telemetria Utilizzo",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Monitoraggio passivo in tempo reale delle sessioni social su UsageStatsManager.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        if (!hasUsagePermission) {
                            // Stato Avviso: Permesso non concesso
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFFFF3E0),
                                border = BorderStroke(1.dp, Color(0xFFFFB74D))
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "⚠️ Permesso Accesso Dati di Utilizzo Richiesto",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFE65100)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Per consentire all'app di rilevare quando utilizzi un'applicazione monitorata in primo piano, concedi l'accesso nelle Impostazioni di sistema.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF5D4037)
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Button(
                                        onClick = {
                                            usageSettingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFFE65100),
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Concedi Permesso Utilizzo App",
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        } else {
                            // Permesso concesso: Controlli Servizio & Indicatore Live
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Badge stato servizio
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isServiceRunning) Color(0xFFE8F5E9) else Color(0xFFFFEBEE)
                                ) {
                                    Text(
                                        text = if (isServiceRunning) "● SERVIZIO ATTIVO" else "○ SERVIZIO INATTIVO",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isServiceRunning) Color(0xFF2E7D32) else Color(0xFFC62828),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }

                                // Bottone Avvia / Ferma
                                if (isServiceRunning) {
                                    Button(
                                        onClick = { viewModel.stopMonitoringService(context) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.errorContainer,
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    ) {
                                        Text(
                                            text = "Ferma Monitoraggio",
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
                                                startMonitoringAfterNotificationResult = true
                                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                viewModel.startProxyMonitoring(context)
                                            }
                                        }
                                    ) {
                                        Text("Avvia Monitoraggio")
                                    }
                                }
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFFFFF3E0),
                                    border = BorderStroke(1.dp, Color(0xFFFFB74D))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "⚠ Permesso Notifiche disattivato",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFE65100)
                                        )
                                        Text(
                                            text = "Abilita le notifiche per mostrare la barra di monitoraggio attivo in alto.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF5D4037)
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = Color(0xFFE65100),
                                                    contentColor = Color.White
                                                ),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Consenti", style = MaterialTheme.typography.labelMedium)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                                    }
                                                    context.startActivity(intent)
                                                },
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Impostazioni", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Indicatore Live Sessione Attiva
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = if (activePackage != null) Color(0xFFE0F2F1) else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (activePackage != null) Color(0xFF26A69A) else MaterialTheme.colorScheme.outlineVariant
                                )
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
                                            text = if (activePackage != null) "🟢 Sessione Social in Corso" else "⚪ Nessun social aperto",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = if (activePackage != null) Color(0xFF004D40) else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = activePackage ?: if (isServiceRunning) "In ascolto in background..." else "Servizio fermo",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    if (activePackage != null) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFF00796B)
                                        ) {
                                            Text(
                                                text = "${activeSessionDurationSec}s",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

            // --- CARD 3: SCRAPER DINAMICO E BENESSERE DIGITALE ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = "Scraper Dinamico",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Scraping locale dei contenuti su Instagram, conteggio scroll e rilevamento doomscrolling.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        // Stato Servizio Accessibilità
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isAccessibilityEnabled) Color(0xFFE8F5E9) else Color(0xFFFFEBEE)
                            ) {
                                Text(
                                    text = if (isAccessibilityEnabled) "✓ ACCESSIBILITÀ ATTIVA" else "⚠️ ACCESSIBILITÀ DISABILITATA",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isAccessibilityEnabled) Color(0xFF2E7D32) else Color(0xFFC62828),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }

                            if (!isAccessibilityEnabled) {
                                Button(
                                    onClick = {
                                        accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }
                                ) {
                                    Text("Abilita")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Metriche Interazione (Scroll, Click, Dwell)
                        Text(
                            text = if (activePackage != null) "Sessione in corso:" else "Ultimi dati registrati:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Scroll Count
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "$scrollCountInSession",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Scroll",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            // Click / Interazioni attive
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "$activeClickCountInSession",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    Text(
                                        text = "Click/Attivi",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            // Dwell Time
                            Surface(
                                modifier = Modifier.weight(1.2f),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = if (averageDwellTimeMs > 0) "${averageDwellTimeMs}ms" else "-",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                    Text(
                                        text = "Dwell Medio",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Stato Doomscrolling Passivo
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = if (isPassiveScrolling) Color(0xFFFFEBEE) else Color(0xFFE8F5E9),
                            border = BorderStroke(
                                1.dp,
                                if (isPassiveScrolling) Color(0xFFE57373) else Color(0xFF81C784)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isPassiveScrolling) {
                                        "⚠️ DOOMSCROLLING PASSIVO RILEVATO\n(≥8 scroll/min, interazioni minime, dwell rapido)"
                                    } else {
                                        "✓ Navigazione normale / attiva"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isPassiveScrolling) Color(0xFFC62828) else Color(0xFF2E7D32)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Punteggio pesato live e badge fase di intervento
                        val phaseLabel = when (interventionPhase) {
                            InterventionPhase.NONE -> "Normale"
                            InterventionPhase.PRE_ALERT -> "Pre-allerta"
                            InterventionPhase.INTERVENTION -> "Intervento"
                        }
                        val phaseContainerColor = when (interventionPhase) {
                            InterventionPhase.NONE -> Color(0xFFE8F5E9)
                            InterventionPhase.PRE_ALERT -> Color(0xFFFFF8E1)
                            InterventionPhase.INTERVENTION -> Color(0xFFFFEBEE)
                        }
                        val phaseBorderColor = when (interventionPhase) {
                            InterventionPhase.NONE -> Color(0xFF81C784)
                            InterventionPhase.PRE_ALERT -> Color(0xFFFFB300)
                            InterventionPhase.INTERVENTION -> Color(0xFFE57373)
                        }
                        val phaseContentColor = when (interventionPhase) {
                            InterventionPhase.NONE -> Color(0xFF2E7D32)
                            InterventionPhase.PRE_ALERT -> Color(0xFFE65100)
                            InterventionPhase.INTERVENTION -> Color(0xFFC62828)
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = phaseContainerColor,
                            border = BorderStroke(1.dp, phaseBorderColor)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Score pesato: ${String.format(Locale.US, "%.1f", weightedScrollScore)} / $interventionThreshold",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = phaseContentColor
                                )
                                Text(
                                    text = phaseLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = phaseContentColor
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Selettore doppia soglia (Pre-allerta / Intervento) con RangeSlider 1..50
                        var sliderRange by remember(preAlertThreshold, interventionThreshold) {
                            mutableStateOf(preAlertThreshold.toFloat()..interventionThreshold.toFloat())
                        }
                        val displayedPreAlert = sliderRange.start.roundToInt()
                        val displayedIntervention = sliderRange.endInclusive.roundToInt()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Pre-allerta: $displayedPreAlert",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = "Intervento: $displayedIntervention",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        RangeSlider(
                            value = sliderRange,
                            onValueChange = { proposed ->
                                val currentPre = sliderRange.start.roundToInt()
                                val currentInt = sliderRange.endInclusive.roundToInt()
                                var newPre = proposed.start.roundToInt().coerceIn(1, 49)
                                var newInt = proposed.endInclusive.roundToInt().coerceIn(2, 50)
                                if (newPre >= newInt) {
                                    if (newPre != currentPre) {
                                        newPre = (currentInt - 1).coerceAtLeast(1)
                                        newInt = currentInt
                                    } else {
                                        newInt = (currentPre + 1).coerceAtMost(50)
                                        newPre = currentPre
                                    }
                                }
                                sliderRange = newPre.toFloat()..newInt.toFloat()
                            },
                            onValueChangeFinished = {
                                viewModel.setThresholds(
                                    sliderRange.start.roundToInt(),
                                    sliderRange.endInclusive.roundToInt()
                                )
                            },
                            valueRange = 1f..50f,
                            steps = 0,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // --- CARD: MIND-WANDERING AI (BYOK) & ESITI INTERVENTI ---
                var isByokExpanded by remember { mutableStateOf(false) }
                var apiKeyInput by remember { mutableStateOf("") }
                val isPhraseJobBusy = phraseGenerationStatus.isBusy
                val byokStatusLabel = when {
                    hasUserByokKey -> "Chiave BYOK configurata"
                    isGeminiConfigured -> "Chiave debug attiva"
                    else -> "Modalità offline"
                }
                val byokBadgeBg = when {
                    isGeminiConfigured -> Color(0xFFE8F5E9)
                    else -> Color(0xFFFFF8E1)
                }
                val byokBadgeFg = when {
                    isGeminiConfigured -> Color(0xFF2E7D32)
                    else -> Color(0xFFE65100)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isByokExpanded = !isByokExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Mind-Wandering AI (BYOK)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "Pool: ${phrasePoolCounts.day} Giorno · ${phrasePoolCounts.night} Notte · ${phrasePoolCounts.any} Sempre",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = byokBadgeBg
                            ) {
                                Text(
                                    text = byokStatusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = byokBadgeFg,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        if (phraseGenerationStatus.hasFailed) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFFFEBEE),
                                border = BorderStroke(1.dp, Color(0xFFE57373))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "⚠ Generazione frasi non riuscita",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFC62828)
                                    )
                                    Text(
                                        text = "${phraseGenerationStatus.userFacingErrorMessage()} Verranno usate le frasi in cache o di fallback locale.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFC62828)
                                    )
                                    if (isGeminiConfigured && interests.isNotEmpty() && !isPhraseJobBusy) {
                                        OutlinedButton(
                                            onClick = { viewModel.triggerPhraseRefresh() },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            border = BorderStroke(1.dp, Color(0xFFC62828)),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = Color(0xFFC62828)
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
                                color = Color(0xFFFFF3E0),
                                border = BorderStroke(1.dp, Color(0xFFFFB74D))
                            ) {
                                Text(
                                    text = "⏳ Generazione frasi non riuscita (tentativo ${phraseGenerationStatus.runAttemptCount}). Nuovo tentativo automatico in corso...",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFE65100),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                        }

                        Text(
                            text = "Esiti Fase 2: ${interventionStats.exitCount} Uscite · ${interventionStats.continueCount} Continua · ${interventionStats.externalDismissCount} Chiusure esterne",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )

                        if (isByokExpanded) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Quando salvi una chiave Gemini (BYOK), solo i macro-interessi vengono inviati a Google Gemini per generare le frasi; i luoghi restano esclusivamente sul dispositivo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = { apiKeyInput = it },
                                label = { Text("Gemini API Key (BYOK)") },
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
                                        viewModel.saveGeminiApiKey(apiKeyInput)
                                        apiKeyInput = ""
                                    },
                                    enabled = apiKeyInput.isNotBlank(),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Salva chiave")
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearGeminiApiKey()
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
                                onClick = { viewModel.triggerPhraseRefresh() },
                                enabled = isGeminiConfigured && interests.isNotEmpty() && !isPhraseJobBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (isPhraseJobBusy) "Generazione frasi in corso..." else "Rigenera frasi")
                            }
                        }
                    }
                }

            // --- SEZIONE 3: ELENCO E MODIFICA DEGLI INTERESSI ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Interessi ed Attività:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (macroInterests.isNotEmpty() && exportRequestStatus != ExportRequestStatus.NOT_REQUESTED) {
                        OutlinedButton(
                            onClick = { isEditingInterests = !isEditingInterests },
                            enabled = !isImportBusy
                        ) {
                            Text(
                                text = if (isEditingInterests) "Chiudi modifica" else "Modifica interessi",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                if (isEditingInterests && macroInterests.isNotEmpty()) {
                    val editMaxCount = if (exportRequestStatus == ExportRequestStatus.COMPLETED) {
                        InterestCompactor.MAX_MACRO_INTERESTS
                    } else {
                        ManualInterestValidator.MAX_MANUAL_INTERESTS
                    }
                    val editNotice = if (macroInterests.size < ManualInterestValidator.MIN_INTERESTS) {
                        "Aggiungi almeno ${ManualInterestValidator.MIN_INTERESTS - macroInterests.size} interesse per poter salvare. Al salvataggio verrà rigenerato l'intero batch di frasi."
                    } else {
                        "Modifica i macro-interessi (eventuali Luoghi di Interesse estratti dallo ZIP restano invariati). Al salvataggio verranno rigenerate le frasi."
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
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
                                val result = viewModel.saveMacroInterests(updated)
                                if (result is BatchValidationResult.Valid) {
                                    isEditingInterests = false
                                }
                                result
                            },
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

            if (interests.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Nessun interesse salvato nel database locale.\nCompleta l'onboarding o importa un archivio ZIP GDPR.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
            } else {
                interests.forEach { item ->
                    key(item.id) {
                        InterestItemCard(item = item)
                    }
                }
            }
        }
    }
}

/**
 * Singola riga che visualizza una sessione salvata nel database Room.
 */
@Composable
fun SessionRowItem(
    session: SessionMetricEntity,
    modifier: Modifier = Modifier
) {
    val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    val startTimeFormatted = timeFormatter.format(Date(session.startTime))

    val durationText = if (session.endTime != null) {
        val durationSec = (session.endTime - session.startTime) / 1000L
        "${durationSec}s"
    } else {
        "In corso..."
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.packageName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Iniziata alle $startTimeFormatted",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (session.endTime == null) Color(0xFFE8F5E9) else MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (session.endTime == null) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

/**
 * Card per un singolo interesse utente estratto o mock.
 */
@Composable
fun InterestItemCard(
    item: UserInterestEntity,
    modifier: Modifier = Modifier
) {
    val dateFormatter = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
    val formattedDate = dateFormatter.format(Date(item.extractedAt))

    // Badge cromatici distinti per Macro-Interessi e Località
    val (badgeBgColor, badgeTextColor) = when (item.category) {
        "Macro-Interesse" -> Color(0xFFE8EAF6) to Color(0xFF283593) // Macro-Interesse (Mind-Wandering): Indaco
        "Ricerca", "Link Visitato", "Profilo Cercato", "Post Salvato" -> Color(0xFFFFF3E0) to Color(0xFFE65100)
        "Interesse (Hashtag)", "Brand Visualizzato" -> Color(0xFFEDE7F6) to Color(0xFF5E35B1)
        "Brand Affine", "Account Seguito", "Brand & Inserzionisti" -> Color(0xFFFCE4EC) to Color(0xFFC2185B)
        "Luogo di Interesse" -> Color(0xFFE0F2F1) to Color(0xFF00695C) // Località: Teal
        else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = item.topic,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Importato il $formattedDate",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeBgColor
            ) {
                Text(
                    text = item.category,
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeTextColor,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}
