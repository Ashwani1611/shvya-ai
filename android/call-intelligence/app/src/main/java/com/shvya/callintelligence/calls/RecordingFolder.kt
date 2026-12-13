package com.shvya.callintelligence.calls

import android.content.Context
import com.shvya.callintelligence.data.AccountStoragePolicy
import androidx.work.*
import com.shvya.callintelligence.workers.RecordingImportWorker
import java.util.concurrent.TimeUnit

object RecordingFolder {
    fun preferences(context: Context, account: String) = context.getSharedPreferences(
        "shvya_recordings_" + AccountStoragePolicy.accountKey(account), Context.MODE_PRIVATE,
    )

    fun schedule(context: Context, account: String) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val data = workDataOf("account_id" to account)
        val name = "shvya-recordings-" + AccountStoragePolicy.accountKey(account)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            name, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RecordingImportWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints).setInputData(data).build(),
        )
        WorkManager.getInstance(context).enqueueUniqueWork(
            name + "-now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RecordingImportWorker>()
                .setConstraints(constraints).setInputData(data).build(),
        )
    }
}
