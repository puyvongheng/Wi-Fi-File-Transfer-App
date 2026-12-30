package com.koyshare.transfer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.koyshare.database.KoyShareDatabase

/**
 * WorkManager task that flags interrupted active transfers for user-initiated resume/retry
 * after app kill or network dropout.
 */
class TransferRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val db = KoyShareDatabase.getInstance(applicationContext)
        db.deviceDao().markAllOffline()
        return Result.success()
    }
}
