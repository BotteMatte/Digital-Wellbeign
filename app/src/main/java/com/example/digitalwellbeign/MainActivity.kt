package com.example.digitalwellbeign

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import com.example.digitalwellbeign.data.parser.CacheDirZipStager
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import com.example.digitalwellbeign.data.telemetry.UsageStatsHelper
import com.example.digitalwellbeign.ui.screen.AppRootScreen
import com.example.digitalwellbeign.ui.theme.DigitalWellbeignTheme
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_DASHBOARD_DIRECTLY = "OPEN_DASHBOARD_DIRECTLY"
        const val EXTRA_SUPPRESS_PROXY_LAUNCH = "SUPPRESS_PROXY_LAUNCH"
    }

    private val viewModel: MainViewModel by viewModels {
        val database = AppDatabase.getDatabase(applicationContext)
        val parser = GdprZipParser()
        val stager = CacheDirZipStager(
            contentResolver = applicationContext.contentResolver,
            cacheDir = applicationContext.cacheDir,
            packageName = applicationContext.packageName
        )
        val repository = WellbeingRepository(database.wellbeingDao(), parser, stager)
        val usageStatsHelper = UsageStatsHelper(applicationContext)
        val onboardingPrefs = OnboardingPreferences(applicationContext)
        MainViewModel.Factory(
            repository = repository,
            usageStatsHelper = usageStatsHelper,
            onboardingPrefs = onboardingPrefs,
            appContext = applicationContext
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleIntent(intent)
        }
        enableEdgeToEdge()
        setContent {
            DigitalWellbeignTheme {
                AppRootScreen(
                    viewModel = viewModel,
                    onFinishActivity = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return

        if (intent.getBooleanExtra(EXTRA_OPEN_DASHBOARD_DIRECTLY, false)) {
            viewModel.setForceDashboardMode(true)
        }
        if (intent.getBooleanExtra(EXTRA_SUPPRESS_PROXY_LAUNCH, false)) {
            viewModel.setSuppressProxyLaunch(true)
        }

        // Estrazione Uri da ACTION_VIEW o ACTION_SEND (menu Condividi o apertura diretta file)
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
            }
            else -> null
        }

        if (uri != null) {
            // Forza visualizzazione Dashboard/Feedback evitando auto-redirect a Instagram
            viewModel.setForceDashboardMode(true)
            viewModel.importGdprZip(uri)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
        // Scansione silenziosa automatica della cartella Download se in attesa di email
        viewModel.checkAndPerformSilentAutoScan(this)
    }
}
