package com.sloth.carwidget

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

/** Background refreshes only: the 15-minute periodic one and the follow-up polls after lock/unlock. */
class CarWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        CarRepo.refresh(applicationContext, inputData.getBoolean(KEY_FINAL, false))
        return Result.success()
    }

    companion object {
        private const val KEY_FINAL = "final"
        private const val PERIODIC = "car_periodic"
        private const val POLL_TAG = "car_poll"
        private val POLLS = listOf(10L, 25L, 45L, 90L, 130L)

        /** Follow-up checks after lock/unlock; no network constraint so they never wait forever. */
        fun schedulePolls(context: Context) {
            val wm = WorkManager.getInstance(context)
            POLLS.forEach { s ->
                val req = OneTimeWorkRequestBuilder<CarWorker>()
                    .setInitialDelay(s, TimeUnit.SECONDS)
                    .setInputData(workDataOf(KEY_FINAL to (s == POLLS.last())))
                    .addTag(POLL_TAG)
                    .build()
                wm.enqueueUniqueWork("car_poll_$s", ExistingWorkPolicy.REPLACE, req)
            }
        }

        fun cancelPolls(context: Context) =
            WorkManager.getInstance(context).cancelAllWorkByTag(POLL_TAG)

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<CarWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
}
