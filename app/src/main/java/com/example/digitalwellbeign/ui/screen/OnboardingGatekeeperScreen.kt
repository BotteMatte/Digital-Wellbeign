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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * Schermata di configurazione iniziale di InstaWell.
 * Guida l'utente in 3 passaggi: scelta o importazione interessi, permesso di accesso
 * ai dati di utilizzo e attivazione del servizio di accessibilità.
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

    val macroTopics = remember(interests) {
        interests
            .filter {
                it.category != InterestCompactor.CATEGORY_LOCATION &&
                    it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
            }
            .map { it.topic }
    }

    val locale = Locale.getDefault()
    val timestampFormatter = remember(locale) {
        SimpleDateFormat("dd/MM/yyyy HH:mm", locale)
    }

    val step1Complete = interests.isNotEmpty()
    val step1Temporary = step1Complete && exportStatus == ExportRequestStatus.WAITING_EMAIL
    val step2Complete = hasUsagePermission
    val step3Complete = isAccessibilityEnabled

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

    val usageSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    val accessibilitySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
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
                        text = "Configurazione InstaWell",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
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
                        text = "Benvenuto in InstaWell",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Completa questi 3 brevi passaggi per personalizzare le pause e attivare la protezione durante l'uso di Instagram.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // STEP 1: I tuoi interessi
            val step1BadgeText = when {
                step1Temporary -> "Temporanei"
                step1Complete -> "Completato"
                else -> "Da completare"
            }
            OnboardingStepCard(
                stepNumber = "1",
                title = "I tuoi interessi",
                description = when {
                    step1Temporary ->
                        "${macroTopics.size} interessi temporanei salvati. Riceverai comunque frasi personalizzate mentre aspetti il file da Instagram."
                    step1Complete ->
                        "${interests.size} interessi importati dal tuo archivio Instagram e salvati solo sul telefono."
                    exportStatus == ExportRequestStatus.NOT_REQUESTED ->
                        "Richiedi l'archivio dei tuoi dati su Instagram; mentre aspetti l'email potrai scegliere subito 2–10 argomenti che ti interessano."
                    exportStatus == ExportRequestStatus.WAITING_EMAIL ->
                        "Richiesta avviata. Scegli ora 2–10 interessi temporanei per iniziare subito mentre attendi l'email da Instagram."
                    else ->
                        "${interests.size} interessi salvati sul dispositivo."
                },
                isCompleted = step1Complete,
                isTemporary = step1Temporary,
                badgeText = step1BadgeText
            ) {
                val metaDyiUrl = "https://accountscenter.instagram.com/info_and_permissions/dyi/"

                if (step1Complete && exportStatus == ExportRequestStatus.COMPLETED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { launchZipPicker() },
                            enabled = !isImportBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Aggiorna archivio", style = MaterialTheme.typography.labelMedium)
                        }

                        OutlinedButton(
                            onClick = { viewModel.clearInterests() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Ricomincia", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else if (exportStatus == ExportRequestStatus.NOT_REQUESTED) {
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
                                    text = "Come richiedere il file su Instagram:",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "1. Scegli \"Alcune informazioni\" (senza foto, video o messaggi, così il file resta leggero).\n" +
                                        "2. Periodo: Ultimo anno.\n" +
                                        "3. Formato: JSON (solo dati, veloce da importare).",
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
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Richiedi archivio a Instagram",
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
                            onClick = { launchZipPicker() },
                            enabled = !isImportBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Ho già il file ZIP", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Richiesta inviata",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Instagram invierà un'email con il file ZIP (può richiedere da pochi minuti a qualche giorno).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                if (requestTimestamp > 0L) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val formattedTime = timestampFormatter.format(Date(requestTimestamp))
                                    Text(
                                        text = "Richiesta del $formattedTime",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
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
                                        text = "Non hai completato la richiesta? Riapri la pagina",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }

                        InterestEditorSection(
                            initialTopics = macroTopics,
                            minCount = ManualInterestValidator.MIN_INTERESTS,
                            maxCount = ManualInterestValidator.MAX_MANUAL_INTERESTS,
                            showCuratedSuggestions = true,
                            saveButtonLabel = if (step1Temporary) "Aggiorna interessi" else "Salva interessi temporanei",
                            requireChanges = step1Temporary,
                            enabled = !isImportBusy,
                            helperNotice = "Questi interessi ti permettono di usare subito InstaWell e verranno sostituiti appena importi il file di Instagram.",
                            onSave = { topics -> viewModel.saveMacroInterests(topics) }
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
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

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
                            Text("Apri la mia app Email")
                        }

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
                                    "Cerca automaticamente in Download"
                                } else {
                                    "Cerca ora l'archivio in Download"
                                }
                            )
                        }

                        OutlinedButton(
                            onClick = { launchZipPicker() },
                            enabled = !isImportBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Seleziona file ZIP", style = MaterialTheme.typography.labelMedium)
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

                        Text(
                            text = "Suggerimento: puoi anche toccare il file ZIP scaricato e scegliere \"Condividi con InstaWell\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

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

            // STEP 2: Rilevamento apertura app
            OnboardingStepCard(
                stepNumber = "2",
                title = "Rilevamento apertura app",
                description = if (step2Complete) {
                    "Permesso attivo. InstaWell può rilevare quando usi Instagram."
                } else {
                    "Serve a InstaWell per capire quando apri Instagram e misurare la durata della sessione."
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
                        Text("Concedi permesso")
                    }
                }
            }

            // STEP 3: Protezione dallo scorrimento
            OnboardingStepCard(
                stepNumber = "3",
                title = "Protezione dallo scorrimento",
                description = if (step3Complete) {
                    "Servizio attivo. InstaWell è pronto a riconoscere lo scorrimento continuo."
                } else {
                    "Attiva \"InstaWell\" nelle Impostazioni di Accessibilità del telefono per riconoscere lo scorrimento automatico."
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
                        Text("Attiva nelle Impostazioni")
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            if (isSetupComplete) {
                Button(
                    onClick = {
                        viewModel.startMonitoringService(context)
                        viewModel.launchInstagram()
                        onFinishActivity()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    Text(
                        text = "Avvia InstaWell e apri Instagram",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Completa i 3 passaggi sopra (con almeno 2 interessi) per iniziare a usare InstaWell.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenDashboard,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Vai alla Dashboard")
            }
        }
    }
}

/**
 * Card di visualizzazione per ciascuno dei 3 passaggi di configurazione iniziale.
 */
@Composable
private fun OnboardingStepCard(
    stepNumber: String,
    title: String,
    description: String,
    isCompleted: Boolean,
    modifier: Modifier = Modifier,
    isTemporary: Boolean = false,
    badgeText: String = if (isCompleted) "Completato" else "Da completare",
    content: @Composable () -> Unit = {}
) {
    val borderColor = when {
        isTemporary -> MaterialTheme.colorScheme.secondary
        isCompleted -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val circleBg = when {
        isTemporary -> MaterialTheme.colorScheme.secondary
        isCompleted -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val circleFg = when {
        isTemporary -> MaterialTheme.colorScheme.onSecondary
        isCompleted -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeBg = when {
        isTemporary -> MaterialTheme.colorScheme.secondaryContainer
        isCompleted -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val badgeFg = when {
        isTemporary -> MaterialTheme.colorScheme.onSecondaryContainer
        isCompleted -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onTertiaryContainer
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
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
                        color = circleBg,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = stepNumber,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = circleFg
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

                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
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
