package com.example.digitalwellbeign.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Stati UI per il processo di importazione dell'archivio GDPR (.zip).
 */
sealed interface ImportUiState {
    data object Idle : ImportUiState
    data object Loading : ImportUiState
    data class Success(val importedCount: Int) : ImportUiState
    data class Error(val message: String) : ImportUiState
}

/**
 * ViewModel principale responsabile della gestione dello stato della dashboard
 * e dell'interazione con il WellbeingRepository.
 */
class MainViewModel(private val repository: WellbeingRepository) : ViewModel() {

    /**
     * StateFlow contenente l'elenco aggiornato in tempo reale degli interessi dell'utente.
     */
    val interests: StateFlow<List<UserInterestEntity>> = repository.allInterests
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _importState = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    /**
     * Stato reattivo dell'operazione di importazione dell'archivio ZIP.
     */
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    /**
     * Avvia in una coroutine l'importazione dell'archivio GDPR (.zip) dall'[uri] fornito.
     * Aggiorna lo stato in [ImportUiState.Loading], e poi in [ImportUiState.Success] o [ImportUiState.Error].
     */
    fun importGdprZip(uri: Uri) {
        viewModelScope.launch {
            _importState.value = ImportUiState.Loading
            try {
                val count = repository.importInterestsFromZip(uri)
                _importState.value = ImportUiState.Success(importedCount = count)
            } catch (e: Exception) {
                _importState.value = ImportUiState.Error(
                    message = e.localizedMessage ?: "Errore durante l'importazione dell'archivio ZIP"
                )
            }
        }
    }

    /**
     * Ripristina lo stato di importazione a [ImportUiState.Idle].
     */
    fun resetImportState() {
        _importState.value = ImportUiState.Idle
    }

    /**
     * Inserisce 3 interessi mock nel database Room locale per testare persistenza e reattività del Flow.
     */
    fun insertMockInterests() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val mockList = listOf(
                UserInterestEntity(category = "ads_interests", topic = "Mountain Bike", extractedAt = now),
                UserInterestEntity(category = "your_topics", topic = "Fotografia", extractedAt = now),
                UserInterestEntity(category = "ads_interests", topic = "Tecnologia", extractedAt = now)
            )
            repository.insertInterests(mockList)
        }
    }

    /**
     * Svuota la tabella degli interessi nel database Room locale.
     */
    fun clearInterests() {
        viewModelScope.launch {
            repository.clearAllInterests()
        }
    }

    /**
     * Factory personalizzata per iniettare l'istanza del WellbeingRepository nel MainViewModel.
     */
    class Factory(private val repository: WellbeingRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(repository) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
