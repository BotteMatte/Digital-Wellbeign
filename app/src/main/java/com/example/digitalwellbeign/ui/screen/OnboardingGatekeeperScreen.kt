package com.example.digitalwellbeign.ui.screen

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.ManualInterestValidator
import com.example.digitalwellbeign.data.parser.InterestCompactor
import com.example.digitalwellbeign.ui.components.InterestEditorSection
import com.example.digitalwellbeign.ui.viewmodel.ImportUiState
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CASO 1: Schermata di Onboarding e Gatekeeper con gestione asincrona della richiesta GDPR (Fase 1 Asincrona).
 * Differenzia lo stato NOT_REQUESTED (guida alla richiesta) e WAITING_EMAIL (auto-scan cartella Download,
 * intent condivisione e Grace Period non bloccante per l'accesso a Instagram).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingGatekeeperScreen(
    viewModel: MainViewModel,
    onOpenDashboard: () -> Unit,
    onFinishActivity: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val interests by viewModel.interests.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val exportStatus by viewModel.exportRequestStatus.collectAsStateWithLifecycle()
    val requestTimestamp by viewModel.requestTimestamp.collectAsStateWithLifecycle()
    val downloadTreeUri by viewModel.downloadTreeUri.collectAsStateWithLifecycle()
    val autoScanMessage by viewModel.autoScanMessage.collectAsStateWithLifecycle()

    val hasUsagePermission by viewModel.hasUsagePermission.collectAsStateWithLifecycle()
    val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsStateWithLifecycle()
    val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
    val isSetupComplete by viewModel.isSetupComplete.collectAsStateWithLifecycle()
    val isImportBusy by viewModel.isImportBusy.collectAsStateWithLifecycle()

    val macroTopics = interests
        .filter {
            it.category != InterestCompactor.CATEGORY_LOCATION &&
                it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
        }
        .map { it.topic }

    val step1Complete = interests.isNotEmpty()
    val step1Temporary = step1Complete && exportStatus == ExportRequestStatus.WAITING_EMAIL
    val step2Complete = hasUsagePermission
    val step3Complete = isAccessibilityEnabled

    // Launcher per archivio GDPR (.zip)
    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importGdprZip(uri)
        }
    }

    // Launcher per autorizzazione albero cartella Download per scansione automatica
    val openTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.setDownloadTreeUri(context, uri)
            viewModel.scanAndAutoImportZip(context)
        }
    }

    // Launcher per permesso notifiche su Android 13+
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Launcher per impostazioni UsageStats
    val usageSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    // Launcher per impostazioni Servizi di Accessibilità
    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "Configurazione InstaWell",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header introduttivo
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Instagram Gatekeeper & Auto-Import",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Configura il tuo profilo di interessi GDPR e attiva i controlli di benessere digitale per un utilizzo consapevole di Instagram.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f)
                    )
                }
            }

            // STEP 1: Profilo Interessi Instagram (GDPR) con interessi manuali temporanei in attesa
            val step1BadgeText = when {
                step1Temporary -> "✓ INTERESSI TEMPORANEI"
                step1Complete -> "✓ COMPLETATO"
                else -> "⚠️ DA COMPLETARE"
            }
            OnboardingStepCard(
                stepNumber = "1",
                title = "Profilo Interessi Instagram",
                description = when {
                    step1Temporary ->
                        "${macroTopics.size} interessi temporanei salvati. Continuerai a ricevere frasi personalizzate in attesa dello ZIP."
                    step1Complete ->
                        "${interests.size} interessi estratti dallo ZIP GDPR e memorizzati in Room locale."
                    exportStatus == ExportRequestStatus.NOT_REQUESTED ->
                        "Avvia la richiesta dei tuoi dati GDPR su Instagram; mentre aspetti l'email potrai inserire 2–10 interessi per iniziare subito."
                    exportStatus == ExportRequestStatus.WAITING_EMAIL ->
                        "Richiesta inoltrata a Meta. Inserisci 2–10 interessi temporanei per iniziare subito mentre attendi lo ZIP."
                    else ->
                        "${interests.size} interessi memorizzati in Room locale."
                },
                isCompleted = step1Complete,
                isTemporary = step1Temporary,
                badgeText = step1BadgeText
            ) {
                val metaDyiUrl = "https://accountscenter.instagram.com/info_and_permissions/dyi/"

                if (step1Complete && exportStatus == ExportRequestStatus.COMPLETED) {
                    // Stato completato da ZIP GDPR
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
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
                            Text("Aggiorna .ZIP", style = MaterialTheme.typography.labelMedium)
                        }

                        OutlinedButton(
                            onClick = { viewModel.clearInterests() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Ricomincia", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else if (exportStatus == ExportRequestStatus.NOT_REQUESTED) {
                    // STATO 1A: NOT_REQUESTED
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "📋 Istruzioni rapide su Meta:",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "1. Seleziona \"Alcune informazioni\" (escludi Foto/Video e Messaggi per restare sotto 100 MB).\n" +
                                            "2. Intervallo di date: Ultimo anno (massimo 1 anno).\n" +
                                            "3. Formato: JSON (solo dati, senza media).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Button(
                            onClick = {
                                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(metaDyiUrl)).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                try {
                                    context.startActivity(browserIntent)
                                } catch (_: Exception) {
                                    Toast.makeText(context, "Impossibile aprire il browser", Toast.LENGTH_SHORT).show()
                                }
                                viewModel.startExportRequest(context)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Text(
                                text = "1. Richiedi dati a Instagram",
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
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
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Ho già lo ZIP", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else {
                    // STATO 1B: WAITING_EMAIL (sia senza interessi sia con interessi temporanei)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFE3F2FD),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(text = "📩 ", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "Richiesta inviata!",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0D47A1)
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Instagram impiega da pochi minuti a qualche giorno per inviarti l'email con il file ZIP.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF1565C0)
                                )
                                if (requestTimestamp > 0L) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val formattedTime = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                                        .format(Date(requestTimestamp))
                                    Text(
                                        text = "Inviata il: $formattedTime",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF1976D2)
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(metaDyiUrl)).apply {
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                        try {
                                            context.startActivity(browserIntent)
                                        } catch (_: Exception) {
                                            Toast.makeText(context, "Impossibile aprire il browser", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                ) {
                                    Text(
                                        text = "Non hai completato la richiesta? Riapri Meta",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }

                        // Editor interessi temporanei (2–10)
                        InterestEditorSection(
                            initialTopics = macroTopics,
                            minCount = ManualInterestValidator.MIN_INTERESTS,
                            maxCount = ManualInterestValidator.MAX_MANUAL_INTERESTS,
                            showCuratedSuggestions = true,
                            saveButtonLabel = if (step1Temporary) "Aggiorna interessi temporanei" else "Salva interessi temporanei",
                            requireChanges = step1Temporary,
                            enabled = !isImportBusy,
                            helperNotice = "Questi interessi sono temporanei e verranno sostituiti automaticamente all'importazione dello ZIP di Instagram.",
                            onSave = { topics -> viewModel.saveMacroInterests(topics) }
                        )

                        // Messaggio esito scansione cartella Download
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
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        // Pulsante Apri Email
                        Button(
                            onClick = {
                                val emailIntent = Intent(Intent.ACTION_MAIN).apply {
                                    addCategory(Intent.CATEGORY_APP_EMAIL)
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                try {
                                    context.startActivity(emailIntent)
                                } catch (_: Exception) {
                                    val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse("mailto:")).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    try {
                                        context.startActivity(fallbackIntent)
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "Nessuna app email trovata", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("✉️ Apri la mia app Email")
                        }

                        // Pulsante Auto-Import da Download
                        OutlinedButton(
                            onClick = {
                                if (downloadTreeUri.isNullOrBlank()) {
                                    openTreeLauncher.launch(null)
                                } else {
                                    viewModel.scanAndAutoImportZip(context)
                                }
                            },
                            enabled = !isImportBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (downloadTreeUri.isNullOrBlank()) {
                                    "📁 Abilita Auto-Import da Download"
                                } else {
                                    "🔍 Cerca ora lo ZIP in Download"
                                }
                            )
                        }

                        // Pulsante Seleziona manualmente
                        OutlinedButton(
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
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Seleziona ZIP manualmente", style = MaterialTheme.typography.labelMedium)
                        }

                        if (step1Temporary) {
                            OutlinedButton(
                                onClick = { viewModel.clearInterests() },
                                enabled = !isImportBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Ricomincia", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        // Mini-suggerimento Condividi con InstaWell
                        Text(
                            text = "💡 Oppure tocca il file ZIP scaricato nel browser/file manager e scegli \"Condividi con InstaWell\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Indicatore di caricamento importazione in corso
                if (importState is ImportUiState.Loading) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Importazione dell'archivio in corso...",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else if (importState is ImportUiState.Error) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Errore: ${(importState as ImportUiState.Error).message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            // STEP 2: UsageStats Permission
            OnboardingStepCard(
                stepNumber = "2",
                title = "Permesso Utilizzo App (UsageStats)",
                description = if (step2Complete) {
                    "Permesso concesso. Il sistema è autorizzato a rilevare il tempo di utilizzo."
                } else {
                    "Permette all'app di monitorare in tempo reale le sessioni in primo piano."
                },
                isCompleted = step2Complete
            ) {
                if (!step2Complete) {
                    Button(
                        onClick = {
                            usageSettingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Concedi Permesso UsageStats")
                    }
                }
            }

            // STEP 3: Accessibility Service
            OnboardingStepCard(
                stepNumber = "3",
                title = "Servizio Accessibilità (Scraper)",
                description = if (step3Complete) {
                    "Servizio di accessibilità attivo. Conteggio scroll e rilevamento doomscrolling pronti."
                } else {
                    "Abilita 'InstagramScraperService' nelle Impostazioni di Accessibilità del dispositivo."
                },
                isCompleted = step3Complete
            ) {
                if (!step3Complete) {
                    Button(
                        onClick = {
                            accessibilitySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Abilita Accessibilità")
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // GESTIONE AZIONE PRINCIPALE
            if (isSetupComplete) {
                // Setup completato (con ZIP GDPR o interessi temporanei + permessi attivi)
                Button(
                    onClick = {
                        viewModel.startMonitoringService(context)
                        viewModel.launchInstagram()
                        onFinishActivity()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2E7D32),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    Text(
                        text = "🚀 Avvia Monitoraggio e Apri Instagram",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Completa i passaggi sopra (inclusi almeno 2 interessi) per iniziare il monitoraggio del benessere digitale.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // Bottone per accedere alla Dashboard di Debug/Configurazione
            OutlinedButton(
                onClick = onOpenDashboard,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apri Dashboard Debug / Impostazioni")
            }
        }
    }
}

/**
 * Card di visualizzazione per ciascuno dei 3 step obbligatori di onboarding.
 */
@Composable
private fun OnboardingStepCard(
    stepNumber: String,
    title: String,
    description: String,
    isCompleted: Boolean,
    modifier: Modifier = Modifier,
    isTemporary: Boolean = false,
    badgeText: String = if (isCompleted) "✓ COMPLETATO" else "⚠️ DA COMPLETARE",
    content: @Composable () -> Unit = {}
) {
    val borderColor = when {
        isTemporary -> Color(0xFF1976D2)
        isCompleted -> Color(0xFF4CAF50)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val circleColor = when {
        isTemporary -> Color(0xFF1976D2)
        isCompleted -> Color(0xFF2E7D32)
        else -> MaterialTheme.colorScheme.primary
    }
    val badgeBg = when {
        isTemporary -> Color(0xFFE3F2FD)
        isCompleted -> Color(0xFFE8F5E9)
        else -> Color(0xFFFFF3E0)
    }
    val badgeFg = when {
        isTemporary -> Color(0xFF0D47A1)
        isCompleted -> Color(0xFF2E7D32)
        else -> Color(0xFFE65100)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.5.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = circleColor,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = stepNumber,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            content()
        }
    }
}
