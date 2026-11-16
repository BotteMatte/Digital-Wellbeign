package com.example.digitalwellbeign.data.telemetry

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * Helper per la gestione della telemetria passiva tramite [UsageStatsManager]
 * e per la verifica e richiesta dei relativi permessi utente ([AppOpsManager]).
 */
class UsageStatsHelper(
    private val context: Context
) {

    companion object {
        /**
         * Insieme di package monitorati di default per i test e l'uso reale.
         */
        val DEFAULT_MONITORED_PACKAGES: Set<String> = setOf(
            "com.instagram.android",
            "com.android.chrome",
            "com.android.settings"
        )

        /**
         * Intervallo temporale di default per il lookback degli eventi (60 secondi).
         */
        const val DEFAULT_LOOKBACK_MS: Long = 60_000L

        /**
         * Finestra iniziale di bootstrap (10 minuti) per rilevare l'app in foreground
         * anche se è stata aperta prima dell'avvio del monitoraggio.
         */
        const val BOOTSTRAP_LOOKBACK_MS: Long = 10 * 60_000L
    }

    private val appOpsManager: AppOpsManager? by lazy {
        context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
    }

    private val usageStatsManager: UsageStatsManager? by lazy {
        context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
    }

    // Mantenimento dello stato per evitare la chiusura indebita della sessione a 60 secondi
    // quando l'utente rimane nella stessa Activity senza generare nuovi eventi RESUMED.
    private var currentForegroundPackage: String? = null
    private var lastCheckTime: Long = 0L

    /**
     * Resetta lo stato di tracciamento memorizzato (es. allo stop del servizio o a schermo spento).
     */
    fun resetTrackingState() {
        currentForegroundPackage = null
        lastCheckTime = 0L
    }

    /**
     * Verifica in modo affidabile se l'utente ha concesso l'accesso alle statistiche di utilizzo
     * verificando lo stato dell'operazione [AppOpsManager.OPSTR_GET_USAGE_STATS].
     *
     * @return `true` se il permesso è stato concesso (MODE_ALLOWED), `false` altrimenti.
     */
    fun hasUsageStatsPermission(): Boolean {
        val appOps = appOpsManager ?: return false
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Restituisce un [Intent] con action [Settings.ACTION_USAGE_ACCESS_SETTINGS]
     * per permettere all'utente di aprire la schermata delle impostazioni di sistema
     * e abilitare l'accesso ai dati di utilizzo.
     */
    fun getUsageAccessSettingsIntent(): Intent {
        return Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    }

    /**
     * Verifica se il servizio di accessibilità [InstagramScraperService] è attualmente abilitato
     * nelle impostazioni di sistema del dispositivo.
     *
     * @return `true` se il servizio è abilitato, `false` altrimenti.
     */
    fun isAccessibilityServiceEnabled(): Boolean {
        val expectedService = "${context.packageName}/${InstagramScraperService::class.java.name}"
        val expectedShort = "${context.packageName}/.data.telemetry.InstagramScraperService"
        val enabledServices = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (_: Exception) {
            null
        } ?: return false

        return enabledServices.split(":").any { item ->
            val trimmed = item.trim()
            trimmed.equals(expectedService, ignoreCase = true) ||
            trimmed.equals(expectedShort, ignoreCase = true) ||
            (trimmed.contains(context.packageName) && trimmed.contains("InstagramScraperService"))
        }
    }

    /**
     * Restituisce un [Intent] con action [Settings.ACTION_ACCESSIBILITY_SETTINGS]
     * per permettere all'utente di aprire direttamente la schermata di abilitazione
     * dei servizi di accessibilità.
     */
    fun getAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    /**
     * Verifica se l'app di Instagram (o il pacchetto social indicato) è installata sul dispositivo.
     *
     * @param packageName Nome pacchetto da verificare (default: com.instagram.android).
     * @return `true` se il pacchetto è presente, `false` altrimenti.
     */
    fun isInstagramInstalled(packageName: String = "com.instagram.android"): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Ottiene l'Intent di avvio ufficiale per Instagram tramite PackageManager,
     * aggiunge il flag [Intent.FLAG_ACTIVITY_NEW_TASK] e lancia l'app originale.
     *
     * @param packageName Nome pacchetto da avviare (default: com.instagram.android).
     * @return `true` se l'Activity è stata avviata con successo, `false` se l'app non è installata o non avviabile.
     */
    fun launchOriginalInstagram(packageName: String = "com.instagram.android"): Boolean {
        val launchIntent = try {
            context.packageManager.getLaunchIntentForPackage(packageName)
        } catch (_: Exception) {
            null
        } ?: return false

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Interroga [UsageStatsManager.queryEvents] per rilevare le transizioni di primo piano.
     * Mantiene in memoria [currentForegroundPackage] in modo che se l'utente continua a scorrere
     * la stessa schermata (anche oltre i 60 secondi) senza produrre nuovi eventi ACTIVITY_RESUMED,
     * il pacchetto monitorato rimanga valido e la sessione non venga chiusa prematuramente.
     *
     * @param monitoredPackages Insieme di package monitorati (default: Instagram, Chrome e Settings).
     * @param lookbackMs Finestra di lookback in millisecondi (default: 60_000 ms).
     * @return Il [packageName] attualmente in foreground se appartiene a [monitoredPackages], altrimenti `null`.
     */
    fun getForegroundSocialPackage(
        monitoredPackages: Set<String> = DEFAULT_MONITORED_PACKAGES,
        lookbackMs: Long = DEFAULT_LOOKBACK_MS
    ): String? {
        val manager = usageStatsManager ?: return null
        val now = System.currentTimeMillis()

        val beginTime = if (lastCheckTime == 0L) {
            now - maxOf(lookbackMs, BOOTSTRAP_LOOKBACK_MS)
        } else {
            // Leggero overlap di 2s per non perdere eventi al limite del campionamento
            maxOf(lastCheckTime - 2_000L, now - lookbackMs)
        }
        lastCheckTime = now

        val usageEvents = manager.queryEvents(beginTime, now)
        if (usageEvents != null) {
            val event = UsageEvents.Event()
            while (usageEvents.hasNextEvent()) {
                usageEvents.getNextEvent(event)
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED,
                    @Suppress("DEPRECATION")
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                        currentForegroundPackage = event.packageName
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED,
                    @Suppress("DEPRECATION")
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                        if (event.packageName == currentForegroundPackage) {
                            currentForegroundPackage = null
                        }
                    }
                }
            }
        }

        // Se durante questo ciclo non ci sono stati eventi (utente fermo nella stessa Activity),
        // currentForegroundPackage mantiene il valore precedente senza resettarsi a null.
        return if (currentForegroundPackage != null && currentForegroundPackage in monitoredPackages) {
            currentForegroundPackage
        } else {
            null
        }
    }
}
