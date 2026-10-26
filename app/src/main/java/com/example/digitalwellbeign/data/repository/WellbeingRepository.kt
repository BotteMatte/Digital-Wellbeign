package com.example.digitalwellbeign.data.repository

import android.net.Uri
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.local.WellbeingDao
import com.example.digitalwellbeign.data.parser.GdprZipParser
import kotlinx.coroutines.flow.Flow

/**
 * Repository che gestisce l'accesso e l'astrazione dei dati per il WellbeingDao e per il parsing dei file GDPR.
 * Fa da tramite tra le sorgenti dati (database locale Room, parser ZIP) e i ViewModel dell'applicazione.
 */
class WellbeingRepository(
    private val dao: WellbeingDao,
    private val parser: GdprZipParser
) {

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

    /**
     * Esegue il parsing in streaming dell'archivio ZIP GDPR all'[uri] specificato,
     * inserisce gli interessi estratti nel database Room tramite il DAO
     * e restituisce il numero di interessi estratti.
     */
    suspend fun importInterestsFromZip(uri: Uri): Int {
        val extractedInterests = parser.parseInterestsFromZip(uri)
        dao.insertInterests(extractedInterests)
        return extractedInterests.size
    }
}
