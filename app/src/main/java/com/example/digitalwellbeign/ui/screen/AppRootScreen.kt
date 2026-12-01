package com.example.digitalwellbeign.ui.screen

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.digitalwellbeign.ui.viewmodel.ImportUiState
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel
import java.util.Locale

/**
 * Schermata radice dell'applicazione che implementa il Proxy Launcher / Gatekeeper per Instagram.
 *
 * Flusso decisionale:
 * - CASO 1 (isSetupComplete == false): Mostra la schermata bloccante di Onboarding Obbligatorio.
 * - CASO 2 (isSetupComplete == true && forceDashboardMode == false): Schermata rapida (1.5s) con auto-lancio di Instagram.
 * - CASO 3 (forceDashboardMode == true): Mostra la DashboardScreen completa (Debug/Fasi 2, 3 e 4).
 */
@Composable
fun AppRootScreen(
    viewModel: MainViewModel,
    onFinishActivity: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isSetupComplete by viewModel.isSetupComplete.collectAsStateWithLifecycle()
    val forceDashboardMode by viewModel.forceDashboardMode.collectAsStateWithLifecycle()
    val suppressProxyLaunch by viewModel.suppressProxyLaunch.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()

    if (importState is ImportUiState.ArchiveTooLarge) {
        val state = importState as ImportUiState.ArchiveTooLarge
        val sizeText = state.sizeBytes?.let { bytes ->
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            " (${String.format(Locale.ITALY, "%.1f", mb)} MB)"
        } ?: ""
        AlertDialog(
            onDismissRequest = { viewModel.resetImportState() },
            title = { Text("Archivio troppo grande") },
            text = {
                Text(
                    "L'archivio selezionato$sizeText supera il limite massimo di 100 MB e non può essere importato. " +
                        "Richiedi un nuovo export da Instagram selezionando solo formato JSON / senza media e un intervallo di massimo 1 anno."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.resetImportState() }) {
                    Text("Ho capito")
                }
            }
        )
    }

    when {
        forceDashboardMode -> {
            // CASO 3: Dashboard di Debug e Controllo Completa
            DashboardScreen(
                viewModel = viewModel,
                onFinishActivity = onFinishActivity,
                modifier = modifier
            )
        }
        !isSetupComplete -> {
            // CASO 1: Onboarding Bloccante
            OnboardingGatekeeperScreen(
                viewModel = viewModel,
                onOpenDashboard = { viewModel.setForceDashboardMode(true) },
                onFinishActivity = onFinishActivity,
                modifier = modifier
            )
        }
        suppressProxyLaunch -> {
            // Tap da notifica con setup già completo: apre Dashboard evitando il lancio proxy
            DashboardScreen(
                viewModel = viewModel,
                onFinishActivity = onFinishActivity,
                modifier = modifier
            )
        }
        else -> {
            // CASO 2: Transizione rapida di lancio Proxy verso Instagram (1.5 secondi)
            ProxyLaunchScreen(
                viewModel = viewModel,
                onFinishActivity = onFinishActivity,
                modifier = modifier
            )
        }
    }
}
