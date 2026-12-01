package com.example.digitalwellbeign.data.repository

import android.net.Uri
import android.util.Log
import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.local.UserInterestEntity
import com.example.digitalwellbeign.data.local.WellbeingDao
import com.example.digitalwellbeign.data.parser.CacheDirZipStager
import com.example.digitalwellbeign.data.parser.GdprImportResult
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.parser.InterestCompactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Repository che gestisce l'accesso e l'astrazione dei dati per il WellbeingDao e per il parsing dei file GDPR.
 * Fa da tramite tra le sorgenti dati (database locale Room, stager SAF, parser ZIP) e i ViewModel dell'applicazione.
 */
class WellbeingRepository(
    private val dao: WellbeingDao,
    private val parser: GdprZipParser,
    private val stager: CacheDirZipStager? = null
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

    val cachedPhrases: Flow<List<MindWanderingPhraseEntity>> = dao.getAllCachedPhrases()

    val outcomeCounts: Flow<List<WellbeingDao.OutcomeCountRow>> = dao.getOutcomeCounts()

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
     * Svuota atomicamente interessi utente e cache delle frasi di positive mind-wandering.
     */
    suspend fun clearAllInterestsAndCachedPhrases() {
        dao.clearAllInterestsAndCachedPhrases()
    }

    /**
     * Sostituisce atomicamente i soli macro-interessi (preservando i luoghi) e svuota la cache frasi.
     */
    suspend fun replaceMacroInterestsAndClearPhrases(macroInterests: List<UserInterestEntity>) {
        dao.replaceMacroInterestsAndClearPhrases(macroInterests)
    }

    /**
     * Sostituisce atomicamente tutti gli interessi e svuota la cache frasi.
     */
    suspend fun replaceAllInterestsAndClearPhrases(interests: List<UserInterestEntity>) {
        dao.replaceAllInterestsAndClearPhrases(interests)
    }

    /**
     * Restituisce il conteggio degli interessi memorizzati nel database.
     */
    suspend fun getInterestsCount(): Int {
        return dao.getInterestsCount()
    }

    /**
     * Esegue staging sicuro in `cacheDir` (con blocco rigido > 100 MiB), parsing ad accesso casuale via `ZipFile`
     * e sostituzione atomica in Room degli interessi estratti. Non modifica Room in caso di errore o archivio vuoto.
     */
    suspend fun importInterestsFromZip(uri: Uri): GdprImportResult {
        val activeStager = stager
            ?: return GdprImportResult.ReadError("CacheDirZipStager non configurato")

        val scopeContext = coroutineContext
        val result = activeStager.stageAndParse(uri) { file, compressedSizeBytes, stageCopyMs ->
            parser.parseInterestsFromFile(
                file = file,
                compressedSizeBytes = compressedSizeBytes,
                stageCopyMs = stageCopyMs,
                isCancelled = { !scopeContext.isActive }
            )
        }

        if (result is GdprImportResult.Success) {
            val t = result.telemetry
            runCatching {
                Log.d(
                    "GdprImportTelemetry",
                    "size=${t.compressedSizeBytes}B copy=${t.stageCopyMs}ms lookup=${t.entryLookupMs}ms " +
                        "parse=${t.parseMs}ms compact=${t.compactorMs}ms total=${t.totalMs}ms " +
                        "matched=${t.matchedEntries} skipped=${t.skippedEntries} failed=${t.failedEntries} " +
                        "decompressed=${t.decompressedBytesRead}B interests=${result.interests.size}"
                )
            }
            val hasVisibleInterests = result.interests.any {
                it.category != InterestCompactor.CATEGORY_SECONDARY_LOCATION
            }
            if (hasVisibleInterests) {
                dao.replaceAllInterestsAndClearPhrases(result.interests)
            }
        }
        return result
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
