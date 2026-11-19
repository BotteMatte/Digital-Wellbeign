package com.example.digitalwellbeign.data.parser

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.util.Locale

/**
 * Helper per la scansione automatica della cartella Download (o di qualsiasi albero SAF autorizzato)
 * alla ricerca di file ZIP esportati da Instagram.
 */
class ZipAutoDetector(private val context: Context) {

    /**
     * Cerca all'interno dell'albero documentale individuato da [treeUri] il file ZIP di Instagram più idoneo.
     * Criteri:
     * - Nome file che inizia con "instagram" (case-insensitive) e termina con ".zip".
     * - Preferibilmente con timestamp di modifica successivo a [requestTimestamp], altrimenti il più recente assoluto.
     *
     * @param treeUri Uri persistito dell'albero directory concesso dall'utente.
     * @param requestTimestamp Timestamp opzionale della richiesta di export inviata a Meta.
     * @return [DocumentFile] del file individuato, oppure null se nessun file compatibile è presente.
     */
    fun findLatestInstagramZip(treeUri: Uri, requestTimestamp: Long = 0L): DocumentFile? {
        val root = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (_: Exception) {
            null
        } ?: return null

        if (!root.exists() || !root.isDirectory || !root.canRead()) {
            return null
        }

        val allFiles = try {
            root.listFiles()
        } catch (_: Exception) {
            emptyArray<DocumentFile>()
        }

        // Filtra file non directory il cui nome rispetta "instagram*.zip"
        val zipCandidates = allFiles.filter { file ->
            if (file.isDirectory) return@filter false
            val name = file.name?.lowercase(Locale.ROOT) ?: return@filter false
            name.startsWith("instagram") && name.endsWith(".zip")
        }

        if (zipCandidates.isEmpty()) {
            return null
        }

        // Se è presente un timestamp di richiesta, cerca prioritariamente file modificati dopo la richiesta
        if (requestTimestamp > 0L) {
            val afterRequestFiles = zipCandidates.filter { it.lastModified() >= requestTimestamp }
            if (afterRequestFiles.isNotEmpty()) {
                return afterRequestFiles.maxByOrNull { it.lastModified() }
            }
        }

        // Fallback sul file Instagram ZIP più recente in assoluto
        return zipCandidates.maxByOrNull { it.lastModified() }
    }
}
