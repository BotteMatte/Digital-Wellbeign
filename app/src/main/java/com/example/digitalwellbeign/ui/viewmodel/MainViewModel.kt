package com.example.digitalwellbeign.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
