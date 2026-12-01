package com.example.digitalwellbeign.data.local

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Stato della richiesta di esportazione dati GDPR a Instagram.
 */
enum class ExportRequestStatus {
    /**
     * L'utente non ha ancora richiesto i dati a Instagram.
     */
    NOT_REQUESTED,

    /**
     * L'utente ha avviato la richiesta e sta aspettando l'email con il download da Meta.
     */
    WAITING_EMAIL,

    /**
     * Il file .zip è stato importato con successo nel database Room locale.
     */
    COMPLETED
}

/**
 * Helper per la persistenza dello stato dell'onboarding e della richiesta GDPR su SharedPreferences.
 */
class OnboardingPreferences(
    private val prefs: SharedPreferences
) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )
    )

    var exportRequestStatus: ExportRequestStatus
        get() {
            val raw = prefs.getString(KEY_EXPORT_STATUS, ExportRequestStatus.NOT_REQUESTED.name)
            return try {
                ExportRequestStatus.valueOf(raw ?: ExportRequestStatus.NOT_REQUESTED.name)
            } catch (_: IllegalArgumentException) {
                ExportRequestStatus.NOT_REQUESTED
            }
        }
        set(value) {
            prefs.edit().putString(KEY_EXPORT_STATUS, value.name).apply()
        }

    var requestTimestamp: Long
        get() = prefs.getLong(KEY_REQUEST_TIMESTAMP, 0L)
        set(value) {
            prefs.edit().putLong(KEY_REQUEST_TIMESTAMP, value).apply()
        }

    var downloadTreeUri: String?
        get() = prefs.getString(KEY_DOWNLOAD_TREE_URI, null)
        set(value) {
            prefs.edit().putString(KEY_DOWNLOAD_TREE_URI, value).apply()
        }

    var lastRejectedAutoScanSignature: String?
        get() = prefs.getString(KEY_LAST_REJECTED_AUTO_SCAN_SIG, null)
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_LAST_REJECTED_AUTO_SCAN_SIG).apply()
            } else {
                prefs.edit().putString(KEY_LAST_REJECTED_AUTO_SCAN_SIG, value).apply()
            }
        }

    val preAlertThreshold: Int
        get() = readNormalizedThresholds().first

    val interventionThreshold: Int
        get() = readNormalizedThresholds().second

    /**
     * Salva in modo persistente le soglie di pre-allerta e intervento in una singola
     * chiamata a [SharedPreferences.Editor.apply], applicando il clamping 1..49 / 2..50
     * e l'invariante `preAlert < intervention`.
     */
    fun setThresholds(preAlert: Int, intervention: Int) {
        val (normalizedPre, normalizedInter) = normalizeThresholds(preAlert, intervention)
        prefs.edit()
            .putInt(KEY_PRE_ALERT_THRESHOLD, normalizedPre)
            .putInt(KEY_INTERVENTION_THRESHOLD, normalizedInter)
            .apply()
    }

    private fun readNormalizedThresholds(): Pair<Int, Int> {
        val rawPre = prefs.getInt(KEY_PRE_ALERT_THRESHOLD, DEFAULT_PRE_ALERT_THRESHOLD)
        val rawInter = prefs.getInt(KEY_INTERVENTION_THRESHOLD, DEFAULT_INTERVENTION_THRESHOLD)
        return normalizeThresholds(rawPre, rawInter)
    }

    private fun normalizeThresholds(preAlert: Int, intervention: Int): Pair<Int, Int> {
        var pre = preAlert.coerceIn(MIN_PRE_ALERT, MAX_PRE_ALERT)
        var inter = intervention.coerceIn(MIN_INTERVENTION, MAX_INTERVENTION)
        if (pre >= inter) {
            inter = (pre + 1).coerceAtMost(MAX_INTERVENTION)
            pre = (inter - 1).coerceAtLeast(MIN_PRE_ALERT)
        }
        return pre to inter
    }

    /**
     * Imposta la richiesta come avviata, registrando il timestamp e portando lo stato a WAITING_EMAIL.
     */
    fun markRequestWaiting(timestamp: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putString(KEY_EXPORT_STATUS, ExportRequestStatus.WAITING_EMAIL.name)
            .putLong(KEY_REQUEST_TIMESTAMP, timestamp)
            .apply()
    }

    /**
     * Segna il completamento dell'importazione dell'archivio GDPR in Room.
     */
    fun markCompleted() {
        prefs.edit()
            .putString(KEY_EXPORT_STATUS, ExportRequestStatus.COMPLETED.name)
            .remove(KEY_LAST_REJECTED_AUTO_SCAN_SIG)
            .apply()
    }

    /**
     * Ripristina lo stato a NOT_REQUESTED (es. quando l'utente svuota il DB o per debug).
     */
    fun resetStatus() {
        prefs.edit()
            .putString(KEY_EXPORT_STATUS, ExportRequestStatus.NOT_REQUESTED.name)
            .putLong(KEY_REQUEST_TIMESTAMP, 0L)
            .remove(KEY_LAST_REJECTED_AUTO_SCAN_SIG)
            .apply()
    }

    /**
     * Flusso reattivo delle modifiche allo stato della richiesta esportazione.
     */
    val exportStatusFlow: Flow<ExportRequestStatus> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_EXPORT_STATUS) {
                trySend(exportRequestStatus)
            }
        }
        trySend(exportRequestStatus)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    companion object {
        private const val PREFS_NAME = "onboarding_prefs"
        private const val KEY_EXPORT_STATUS = "export_request_status"
        private const val KEY_REQUEST_TIMESTAMP = "export_request_timestamp"
        private const val KEY_DOWNLOAD_TREE_URI = "download_tree_uri"
        private const val KEY_LAST_REJECTED_AUTO_SCAN_SIG = "last_rejected_auto_scan_sig"
        private const val KEY_PRE_ALERT_THRESHOLD = "pre_alert_threshold"
        private const val KEY_INTERVENTION_THRESHOLD = "intervention_threshold"

        const val DEFAULT_PRE_ALERT_THRESHOLD = 12
        const val DEFAULT_INTERVENTION_THRESHOLD = 20
        const val MIN_PRE_ALERT = 1
        const val MAX_PRE_ALERT = 49
        const val MIN_INTERVENTION = 2
        const val MAX_INTERVENTION = 50
    }
}
