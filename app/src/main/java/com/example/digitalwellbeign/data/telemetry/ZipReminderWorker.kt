package com.example.digitalwellbeign.data.telemetry

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.digitalwellbeign.MainActivity
import com.example.digitalwellbeign.R
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.ExportRequestStatus
import com.example.digitalwellbeign.data.local.OnboardingPreferences
import java.util.concurrent.TimeUnit

/**
 * Worker asincrono per l'invio di promemoria quando l'utente è in attesa dell'email con lo ZIP di Instagram.
 */
class ZipReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = OnboardingPreferences(applicationContext)

        // Se l'utente non è in attesa dell'email, nessuna notifica
        if (prefs.exportRequestStatus != ExportRequestStatus.WAITING_EMAIL) {
            return Result.success()
        }

        // Verifica se il database contiene già interessi
        return try {
            val database = AppDatabase.getDatabase(applicationContext)
            val count = database.wellbeingDao().getInterestsCount()
            if (count > 0) {
                // Interessi già presenti: aggiorna lo stato a COMPLETED e non notificare
                prefs.markCompleted()
                Result.success()
            } else {
                // Ancora in attesa e senza interessi: mostra la notifica
                showReminderNotification(applicationContext)
                Result.success()
            }
        } catch (e: Exception) {
            Result.failure()
        }
    }

    companion object {
        const val REMINDER_CHANNEL_ID = "digital_wellbeing_zip_reminders_channel"
        const val REMINDER_NOTIFICATION_ID = 2002

        const val TAG_ZIP_REMINDER = "zip_reminder_worker_tag"
        private const val WORK_NAME_3H = "zip_reminder_3h"
        private const val WORK_NAME_24H = "zip_reminder_24h"

        /**
         * Schedula i promemoria asincroni a 3 ore e a 24 ore dall'avvio della richiesta.
         */
        fun scheduleReminders(context: Context) {
            val workManager = WorkManager.getInstance(context)

            val work3h = OneTimeWorkRequestBuilder<ZipReminderWorker>()
                .setInitialDelay(3, TimeUnit.HOURS)
                .addTag(TAG_ZIP_REMINDER)
                .build()

            val work24h = OneTimeWorkRequestBuilder<ZipReminderWorker>()
                .setInitialDelay(24, TimeUnit.HOURS)
                .addTag(TAG_ZIP_REMINDER)
                .build()

            workManager.enqueueUniqueWork(WORK_NAME_3H, ExistingWorkPolicy.REPLACE, work3h)
            workManager.enqueueUniqueWork(WORK_NAME_24H, ExistingWorkPolicy.REPLACE, work24h)
        }

        /**
         * Cancella tutti i promemoria schedulati per il download dello ZIP.
         */
        fun cancelReminders(context: Context) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(WORK_NAME_3H)
            workManager.cancelUniqueWork(WORK_NAME_24H)
            workManager.cancelAllWorkByTag(TAG_ZIP_REMINDER)
        }

        /**
         * Mostra direttamente la notifica di promemoria (utilizzabile anche come test manuale immediato).
         */
        fun showReminderNotification(context: Context) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    REMINDER_CHANNEL_ID,
                    "Promemoria Archivio Instagram",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Promemoria per verificare la disponibilità del file ZIP esportato da Meta"
                }
                notificationManager.createNotificationChannel(channel)
            }

            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                REMINDER_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val message =
                "Archivio Instagram pronto? Controlla la tua email, scarica lo ZIP e condividilo con InstaWell (o apri l'app per importarlo automaticamente)."

            val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
                .setContentTitle("Archivio Instagram pronto?")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            notificationManager.notify(REMINDER_NOTIFICATION_ID, notification)
        }
    }
}
