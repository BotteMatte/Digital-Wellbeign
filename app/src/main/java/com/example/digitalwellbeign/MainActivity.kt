package com.example.digitalwellbeign

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import com.example.digitalwellbeign.data.telemetry.UsageStatsHelper
import com.example.digitalwellbeign.ui.screen.DashboardScreen
import com.example.digitalwellbeign.ui.theme.DigitalWellbeignTheme
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val database = AppDatabase.getDatabase(applicationContext)
        val parser = GdprZipParser(applicationContext.contentResolver)
        val repository = WellbeingRepository(database.wellbeingDao(), parser)
        val usageStatsHelper = UsageStatsHelper(applicationContext)
        MainViewModel.Factory(repository, usageStatsHelper)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DigitalWellbeignTheme {
                DashboardScreen(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }
}
