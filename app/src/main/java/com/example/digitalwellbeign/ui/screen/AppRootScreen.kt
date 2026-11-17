package com.example.digitalwellbeign.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel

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
