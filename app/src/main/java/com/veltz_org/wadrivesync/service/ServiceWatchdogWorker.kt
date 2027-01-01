package com.veltz_org.wadrivesync.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * Periodic 60-minute WorkManager watchdog ensuring 24/7 overnight WhatsApp capture continuity.
 *
 * Verifies NotificationListenerService health, calls `requestServiceRebind()` if unbound during
 * Android Doze, keeps `KeepAliveForegroundService` running when tracking is active, and triggers
 * wake catch-up reconciliation (`resumePendingWorkAfterWake`).
 */
class ServiceWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val appCtx = applicationContext
        KeepAliveForegroundService.clearServiceAlert(appCtx, isAccessibility = false)
        KeepAliveForegroundService.ensureRunningIfNeeded(appCtx, "watchdog")
        runCatching {
            com.veltz_org.wadrivesync.web.WhatsAppWebEngine.ensureStarted(appCtx)
        }
        runCatching {
            com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
                .getInstance(appCtx)
                .resumePendingWorkAfterWake("watchdog")
        }
        return Result.success()
    }

    companion object {
        internal const val WATCHDOG_WORK_NAME = "wadrivesync_service_watchdog"
        private const val WATCHDOG_PREFS = "wadrivesync_watchdog_prefs"
        private const val KEY_INTERVAL_60M_MIGRATED = "watchdog_60m_migrated"

        @Volatile
        private var scheduledInProcess: Boolean = false

        fun cancel(context: Context) {
            scheduledInProcess = false
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(WATCHDOG_WORK_NAME)
            }
        }

        /**
         * Schedules a battery-friendly 60-minute periodic watchdog to keep notification monitoring,
         * foreground keep-alive, and missed-message catch-up active 24/7 with minimal idle wakeups.
         * Uses KEEP (after one-time 60m migration) + in-process guard to avoid redundant WorkManager DB writes.
         */
        fun schedule(context: Context) {
            if (scheduledInProcess) return
            val appCtx = context.applicationContext
            runCatching {
                val prefs = appCtx.getSharedPreferences(WATCHDOG_PREFS, Context.MODE_PRIVATE)
                val migrated = prefs.getBoolean(KEY_INTERVAL_60M_MIGRATED, false)
                val policy = if (migrated) {
                    androidx.work.ExistingPeriodicWorkPolicy.KEEP
                } else {
                    androidx.work.ExistingPeriodicWorkPolicy.UPDATE
                }
                val request = androidx.work.PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                    60,
                    java.util.concurrent.TimeUnit.MINUTES
                ).build()
                WorkManager.getInstance(appCtx).enqueueUniquePeriodicWork(
                    WATCHDOG_WORK_NAME,
                    policy,
                    request
                )
                if (!migrated) {
                    prefs.edit().putBoolean(KEY_INTERVAL_60M_MIGRATED, true).apply()
                }
                scheduledInProcess = true
            }
        }
    }
}
