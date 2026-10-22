package com.example.digitalwellbeign

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import com.example.digitalwellbeign.ui.screen.DashboardScreen
import com.example.digitalwellbeign.ui.theme.DigitalWellbeignTheme
import com.example.digitalwellbeign.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val database = AppDatabase.getDatabase(applicationContext)
        val repository = WellbeingRepository(database.wellbeingDao())
        MainViewModel.Factory(repository)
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
}
