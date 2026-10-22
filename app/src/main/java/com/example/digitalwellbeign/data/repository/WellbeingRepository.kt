package com.example.digitalwellbeign.data.repository

import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.local.WellbeingDao
import kotlinx.coroutines.flow.Flow

/**
 * Repository che gestisce l'accesso e l'astrazione dei dati per il WellbeingDao.
 * Fa da tramite tra le sorgenti dati (database locale Room) e i ViewModel dell'applicazione.
 */
class WellbeingRepository(private val dao: WellbeingDao) {

    /**
     * Flusso reattivo con l'elenco di tutti gli interessi ordinati alfabeticamente.
     */
    val allInterests: Flow<List<UserInterestEntity>> = dao.getAllInterests()

    /**
     * Inserisce una lista di interessi ignorando i duplicati già memorizzati su disco.
     */
    suspend fun insertInterests(interests: List<UserInterestEntity>) {
        dao.insertInterests(interests)
    }

    /**
     * Svuota la tabella degli interessi utente.
     */
    suspend fun clearAllInterests() {
        dao.clearAllInterests()
    }
}
