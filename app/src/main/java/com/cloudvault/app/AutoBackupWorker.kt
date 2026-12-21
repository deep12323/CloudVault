package com.cloudvault.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!AutoBackupPreferences.isEnabled(applicationContext)) {
            return@withContext Result.success()
        }

        if (TelegramClient.authState.value !is TelegramAuthState.Ready) {
            TelegramClient.initialize(applicationContext)
            var waited = 0
            while (TelegramClient.authState.value !is TelegramAuthState.Ready && waited < 30) {
                if (TelegramClient.authState.value is TelegramAuthState.Error) {
                    break
                }
                kotlinx.coroutines.delay(500)
                waited++
            }
        }

        val success = AutoBackupManager.performBackupSync(applicationContext)
        CacheManager.enforceRetention(applicationContext)
        if (success) {
            Result.success()
        } else {
            Result.retry()
        }
    }
}
