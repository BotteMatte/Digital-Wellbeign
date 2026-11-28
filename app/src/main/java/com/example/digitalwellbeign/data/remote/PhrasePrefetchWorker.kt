package com.example.digitalwellbeign.data.remote

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.digitalwellbeign.data.local.AppDatabase
import com.example.digitalwellbeign.data.local.GeminiKeyStore
import com.example.digitalwellbeign.data.local.MindWanderingPhraseEntity
import java.util.concurrent.TimeUnit

/**
 * Background worker (`data/remote`) that pre-generates a 24-phrase Italian batch via
 * [GeminiPhraseClient] and atomically swaps Room `mind_wandering_phrases` on success.
 * Triggered explicitly from `MainViewModel` (GDPR import, mock insert, BYOK save, manual refresh).
 */
class PhrasePrefetchWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val UNIQUE_WORK_NAME = "mind_wandering_phrase_prefetch"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
        const val STATUS_SUCCESS = "SUCCESS"
        const val STATUS_NO_KEY = "NO_KEY"
        const val STATUS_NO_INTERESTS = "NO_INTERESTS"
        const val STATUS_ERROR = "ERROR"
        private const val MAX_RETRY_ATTEMPT_INDEX = 2 // 3 total attempts: 0, 1, 2
        private const val INITIAL_BACKOFF_SECONDS = 30L

        fun enqueueRefresh(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<PhrasePrefetchWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    INITIAL_BACKOFF_SECONDS,
                    TimeUnit.SECONDS
                )
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun cancelPending(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        val keyStore = GeminiKeyStore(applicationContext)
        val apiKey = keyStore.resolveApiKey()
            ?: return Result.failure(workDataOf(KEY_STATUS to STATUS_NO_KEY))

        val dao = AppDatabase.getDatabase(applicationContext).wellbeingDao()
        val macroInterests = dao.getTopMacroInterestsOnce(limit = 15)
        if (macroInterests.isEmpty()) {
            return Result.failure(workDataOf(KEY_STATUS to STATUS_NO_INTERESTS))
        }

        val allowPlaceSlot = dao.getLocationCount() > 0
        val client = GeminiPhraseClient()
        val generationResult = client.generateBatch(
            macroInterests = macroInterests.map { it.topic },
            allowPlaceSlot = allowPlaceSlot,
            model = keyStore.resolveModel(),
            apiKey = apiKey
        )

        return when (generationResult) {
            is PhraseGenerationResult.Success -> {
                val now = System.currentTimeMillis()
                val entities = generationResult.phrases.map { validated ->
                    MindWanderingPhraseEntity(
                        text = validated.text,
                        timeSlot = validated.timeSlot,
                        sourceTopic = validated.sourceTopic,
                        lastShownAt = 0L,
                        shownCount = 0,
                        createdAt = now
                    )
                }
                val swapped = dao.replaceCachedPhrasesIfInterestsExist(entities)
                if (swapped) {
                    Result.success(workDataOf(KEY_STATUS to STATUS_SUCCESS))
                } else {
                    Result.failure(workDataOf(KEY_STATUS to STATUS_NO_INTERESTS))
                }
            }

            is PhraseGenerationResult.NonRetryableError -> {
                Result.failure(
                    workDataOf(
                        KEY_STATUS to STATUS_ERROR,
                        KEY_ERROR to generationResult.reason
                    )
                )
            }

            is PhraseGenerationResult.RetryableError -> {
                if (runAttemptCount >= MAX_RETRY_ATTEMPT_INDEX) {
                    Result.failure(
                        workDataOf(
                            KEY_STATUS to STATUS_ERROR,
                            KEY_ERROR to generationResult.reason
                        )
                    )
                } else {
                    Result.retry()
                }
            }
        }
    }
}
