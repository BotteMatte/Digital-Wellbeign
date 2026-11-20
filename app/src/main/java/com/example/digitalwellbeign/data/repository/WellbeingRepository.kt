package com.example.digitalwellbeign.data.repository

import android.net.Uri
import com.example.digitalwellbeign.data.local.SessionMetricEntity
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
     * Flusso reattivo con l'elenco di tutti gli interessi compattati e ordinati per priorità e rilevanza.
     */
    val allInterests: Flow<List<UserInterestEntity>> = dao.getAllInterests()

    /**
     * Flusso reattivo con i soli luoghi di interesse dell'utente (ordinati a partire dalla zona/città principale),
     * predisposto per consigliare in futuro attività vicine alla zona dell'utente.
     */
    val locationsOfInterest: Flow<List<UserInterestEntity>> = dao.getLocationsOfInterest()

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
     * Restituisce il conteggio degli interessi memorizzati nel database.
     */
    suspend fun getInterestsCount(): Int {
        return dao.getInterestsCount()
    }

    /**
     * Esegue il parsing in streaming e il compattamento cross-categoria dell'archivio ZIP GDPR all'[uri] specificato,
     * sostituisce eventuali vecchi record frammentati e restituisce il numero di interessi compattati estratti.
     */
    suspend fun importInterestsFromZip(uri: Uri): Int {
        val extractedInterests = parser.parseInterestsFromZip(uri)
        if (extractedInterests.isNotEmpty()) {
            dao.clearAllInterests()
            dao.insertInterests(extractedInterests)
        } else {
            dao.deleteUnwantedInterests()
        }
        return extractedInterests.size
    }

    // --- Session Metrics ---

    /**
     * Inserisce una nuova sessione di utilizzo e restituisce l'id generato da Room.
     */
    suspend fun insertSession(session: SessionMetricEntity): Long {
        return dao.insertSession(session)
    }

    /**
     * Chiude una sessione impostando il timestamp di fine e l'eventuale flag di scrolling passivo.
     */
    suspend fun closeSession(sessionId: Long, endTime: Long, isPassive: Boolean = false) {
        dao.closeSession(sessionId, endTime, isPassive)
    }

    /**
     * Flusso reattivo con tutte le sessioni ordinate dalla più recente.
     */
    fun getAllSessions(): Flow<List<SessionMetricEntity>> {
        return dao.getAllSessions()
    }

    /**
     * Elimina tutte le sessioni salvate nel database.
     */
    suspend fun clearAllSessions() {
        dao.clearAllSessions()
    }
}
