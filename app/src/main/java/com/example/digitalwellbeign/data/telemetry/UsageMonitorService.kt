package com.example.digitalwellbeign.data.telemetry

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.digitalwellbeign.MainActivity
import com.example.digitalwellbeign.R
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import com.example.digitalwellbeign.data.local.SessionMetricEntity
import com.example.digitalwellbeign.data.parser.GdprZipParser
import com.example.digitalwellbeign.data.repository.WellbeingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Foreground Service che monitora passivamente in tempo reale le sessioni di utilizzo
 * delle app social specificate, salvando le metriche in Room e aggiornando [ActiveSessionTracker].
 */
class UsageMonitorService : Service() {

    companion object {
        const val CHANNEL_ID = "digital_wellbeing_monitor_channel_v2"
        private const val LEGACY_CHANNEL_ID = "digital_wellbeing_monitor_channel"
        const val NOTIFICATION_ID = 2001
        const val ACTION_TOGGLE_MONITORING = "com.example.digitalwellbeign.ACTION_TOGGLE_MONITORING"
        const val ACTION_REPOST_NOTIFICATION = "com.example.digitalwellbeign.ACTION_REPOST_NOTIFICATION"
        private const val CHECK_INTERVAL_MS = 3000L

        /**
         * Avvia il servizio in modalità Foreground.
         */
        fun start(context: Context) {
            val intent = Intent(context, UsageMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * Interrompe il servizio.
         */
        fun stop(context: Context) {
            val intent = Intent(context, UsageMonitorService::class.java)
            context.stopService(intent)
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var monitorJob: Job? = null
    private var exportStatusJob: Job? = null

    private lateinit var usageStatsHelper: UsageStatsHelper
    private lateinit var repository: WellbeingRepository
    private lateinit var onboardingPrefs: OnboardingPreferences
    private var currentSessionStartTime: Long = 0L

    override fun onCreate() {
        super.onCreate()
        usageStatsHelper = UsageStatsHelper(applicationContext)
        onboardingPrefs = OnboardingPreferences(applicationContext)
        val database = AppDatabase.getDatabase(applicationContext)
        val parser = GdprZipParser()
        repository = WellbeingRepository(database.wellbeingDao(), parser)
        ActiveSessionTracker.setServiceRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REPOST_NOTIFICATION) {
            if (ActiveSessionTracker.isServiceRunning.value && monitorJob?.isActive == true) {
                val notificationManager = getSystemService(NotificationManager::class.java)
                notificationManager?.notify(NOTIFICATION_ID, buildNotification())
                return START_NOT_STICKY
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_TOGGLE_MONITORING) {
            val isPaused = ActiveSessionTracker.toggleMonitoringPaused()
            if (isPaused) {
                serviceScope.launch {
                    closeActiveSessionIfAny()
                }
                usageStatsHelper.resetTrackingState()
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.notify(NOTIFICATION_ID, buildNotification(isPaused))
            return START_NOT_STICKY
        }

        ActiveSessionTracker.setMonitoringPaused(false)
        startInForeground()
        startMonitoringLoop()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Mostra la notifica discreta di foreground service per garantire che il processo
     * rimanga attivo ed esente da kill improvvisi del sistema.
     */
    private fun startInForeground() {
        createNotificationChannel()
        val notification = buildNotification(isPaused = ActiveSessionTracker.isMonitoringPaused.value)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        startExportStatusObserver()
    }

    private fun startExportStatusObserver() {
        if (exportStatusJob?.isActive == true) return
        exportStatusJob = serviceScope.launch {
            onboardingPrefs.exportStatusFlow
                .distinctUntilChanged()
                .drop(1)
                .collect { status ->
                    if (ActiveSessionTracker.isServiceRunning.value && monitorJob?.isActive == true) {
                        val notificationManager = getSystemService(NotificationManager::class.java)
                        notificationManager?.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                isPaused = ActiveSessionTracker.isMonitoringPaused.value,
                                exportStatus = status
                            )
                        )
                    }
                }
        }
    }

    /**
     * Costruisce la notifica persistente con tap principale verso la Dashboard
     * e pulsante di azione rapida per mettere in pausa o riattivare il monitoraggio.
     * In stato WAITING_EMAIL ricorda la modalità senza ZIP e offre l'azione rapida "Importa ZIP".
     */
    private fun buildNotification(
        isPaused: Boolean = ActiveSessionTracker.isMonitoringPaused.value,
        exportStatus: ExportRequestStatus = onboardingPrefs.exportRequestStatus
    ): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_SUPPRESS_PROXY_LAUNCH, true)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleIntent = Intent(this, UsageMonitorService::class.java).apply {
            action = ACTION_TOGGLE_MONITORING
        }
        val togglePendingIntent = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val deleteIntent = Intent(this, UsageMonitorService::class.java).apply {
            action = ACTION_REPOST_NOTIFICATION
        }
        val deletePendingIntent = PendingIntent.getService(
            this,
            2,
            deleteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isWaitingForZip = exportStatus == ExportRequestStatus.WAITING_EMAIL
        val contentText = when {
            isPaused && isWaitingForZip -> "Monitoraggio in pausa · Modalità senza ZIP Instagram"
            !isPaused && isWaitingForZip -> "Monitoraggio attivo · Modalità senza ZIP Instagram"
            isPaused -> "Monitoraggio in pausa"
            else -> "Monitoraggio Digital Wellbeing attivo"
        }
        val actionLabel = if (isPaused) "Riattiva" else "Metti in pausa"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Digital Wellbeing")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .addAction(0, actionLabel, togglePendingIntent)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        if (isWaitingForZip) {
            builder.addAction(0, "Importa ZIP", pendingIntent)
        }

        return builder.build()
    }

    private suspend fun closeActiveSessionIfAny() {
        val currentActiveId = ActiveSessionTracker.activeSessionId.value ?: return
        val wasPassive = ActiveSessionTracker.isPassiveScrolling.value ||
            ActiveSessionTracker.hasEverBeenPassiveInSession.value
        repository.closeSession(
            currentActiveId,
            System.currentTimeMillis(),
            isPassive = wasPassive
        )
        ActiveSessionTracker.endSession()
    }

    /**
     * Crea il canale di notifica per dispositivi con Android O (API 26) o superiore.
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Monitoraggio Digital Wellbeing",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifica persistente per il monitoraggio del benessere digitale"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    /**
     * Avvia la coroutine di polling ogni 3 secondi su [Dispatchers.Default]
     * che controlla l'app in foreground se lo schermo è attivo.
     */
    private fun startMonitoringLoop() {
        if (monitorJob != null && monitorJob?.isActive == true) return

        monitorJob = serviceScope.launch {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager

            while (isActive) {
                if (ActiveSessionTracker.isMonitoringPaused.value) {
                    closeActiveSessionIfAny()
                    usageStatsHelper.resetTrackingState()
                    delay(CHECK_INTERVAL_MS)
                    continue
                }

                val isInteractive = powerManager?.isInteractive ?: true

                if (isInteractive) {
                    val foregroundPkg = usageStatsHelper.getForegroundSocialPackage()
                    val currentActiveId = ActiveSessionTracker.activeSessionId.value
                    val currentActivePkg = ActiveSessionTracker.activePackage.value

                    if (foregroundPkg != null) {
                        if (currentActiveId == null || currentActivePkg != foregroundPkg) {
                            // Se un'altra app monitorata era attiva, chiudiamone prima la sessione
                            if (currentActiveId != null) {
                                val wasPassive = ActiveSessionTracker.isPassiveScrolling.value || ActiveSessionTracker.hasEverBeenPassiveInSession.value
                                repository.closeSession(
                                    currentActiveId,
                                    System.currentTimeMillis(),
                                    isPassive = wasPassive
                                )
                            }

                            // Nuova sessione aperta
                            val now = System.currentTimeMillis()
                            currentSessionStartTime = now
                            val newSession = SessionMetricEntity(
                                packageName = foregroundPkg,
                                startTime = now,
                                endTime = null,
                                isPassiveScrolling = false
                            )
                            val newId = repository.insertSession(newSession)
                            ActiveSessionTracker.startSession(newId, foregroundPkg)
                        } else {
                            // Stesso pacchetto ancora in primo piano: aggiorniamo la durata trascorsa
                            val elapsedSec = (System.currentTimeMillis() - currentSessionStartTime) / 1000L
                            ActiveSessionTracker.updateDuration(elapsedSec)
                        }
                    } else {
                        // Nessun social monitorato aperto: se una sessione era attiva, salvala e chiudila
                        if (currentActiveId != null) {
                            val wasPassive = ActiveSessionTracker.isPassiveScrolling.value || ActiveSessionTracker.hasEverBeenPassiveInSession.value
                            repository.closeSession(
                                currentActiveId,
                                System.currentTimeMillis(),
                                isPassive = wasPassive
                            )
                            ActiveSessionTracker.endSession()
                        }
                    }
                } else {
                    // Schermo spento: chiude la sessione attiva per evitare misurazioni fittizie a schermo bloccato
                    val currentActiveId = ActiveSessionTracker.activeSessionId.value
                    if (currentActiveId != null) {
                        val wasPassive = ActiveSessionTracker.isPassiveScrolling.value || ActiveSessionTracker.hasEverBeenPassiveInSession.value
                        repository.closeSession(
                            currentActiveId,
                            System.currentTimeMillis(),
                            isPassive = wasPassive
                        )
                        ActiveSessionTracker.endSession()
                    }
                    usageStatsHelper.resetTrackingState()
                }

                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        exportStatusJob?.cancel()
        monitorJob?.cancel()
        closeActiveSessionSync()
        ActiveSessionTracker.endSession()
        ActiveSessionTracker.resetMetrics()
        usageStatsHelper.resetTrackingState()
        ActiveSessionTracker.setServiceRunning(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun closeActiveSessionSync() {
        val currentActiveId = ActiveSessionTracker.activeSessionId.value ?: return
        runBlocking(Dispatchers.IO) {
            try {
                val wasPassive = ActiveSessionTracker.isPassiveScrolling.value ||
                    ActiveSessionTracker.hasEverBeenPassiveInSession.value
                repository.closeSession(
                    currentActiveId,
                    System.currentTimeMillis(),
                    isPassive = wasPassive
                )
            } catch (_: Exception) {
                // Ignora eventuali eccezioni durante il teardown del database
            }
        }
        ActiveSessionTracker.endSession()
    }

    override fun onDestroy() {
        exportStatusJob?.cancel()
        monitorJob?.cancel()
        closeActiveSessionSync()
        usageStatsHelper.resetTrackingState()
        ActiveSessionTracker.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }
}
