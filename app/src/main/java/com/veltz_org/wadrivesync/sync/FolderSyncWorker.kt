package com.veltz_org.wadrivesync.sync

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
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import java.util.concurrent.TimeUnit

class FolderSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        lastChargingWorkEnqueuedAtMs = 0L
        if (runAttemptCount >= MAX_WORKMANAGER_RUN_ATTEMPTS) {
            return Result.failure()
        }
        if (FolderSyncManager.getPersistedTreeUri(applicationContext) == null) {
            return Result.success()
        }
        val isManual = inputData.getBoolean(KEY_IS_MANUAL, false)
        val forceFull = isManual && inputData.getBoolean(KEY_FORCE_FULL, false)
        val retryAttempt = inputData.getInt(KEY_RETRY_ATTEMPT, 0)
        val repo = WADriveSyncRepository.getInstance(applicationContext)
        // Enforce mandatory persisted 60s hard cooldown before touching Drive/SAF/GAS.
        val remainingCooldownMs = repo.getRemainingSyncCooldownMs()
        if (remainingCooldownMs > 0L) {
            val waitSeconds = ((remainingCooldownMs + 999L) / 1000L).coerceAtLeast(1L)
            val requiresCharging = shouldRequireChargingForRetry(repo.driveSyncMode.value, isManual)
            scheduleRetrySync(
                context = applicationContext,
                forceFull = forceFull,
                isManual = isManual,
                requiresCharging = requiresCharging,
                nextAttempt = retryAttempt,
                delaySeconds = waitSeconds
            )
            return Result.success()
        }
        if (!isManual && !repo.canUploadNow(force = false, reason = "FolderSyncWorker.start")) {
            cancelAllNonChargingWork(applicationContext)
            repo.rescheduleChargingWorkIfPending()
            return Result.success()
        }
        // Keep severe thermal protection active while charging, without blocking normal fast-charging warmth
        val currentlyCharging = repo.isDeviceChargingNow()
        if (!isManual && com.veltz_org.wadrivesync.data.media.MediaSyncHelper.isThermalThrottled(applicationContext, isCharging = currentlyCharging)) {
            val nextDelaySec = nextRetryDelaySeconds(retryAttempt, thermalPaused = true)
                ?: return Result.success()
            val requiresCharging = shouldRequireChargingForRetry(repo.driveSyncMode.value, isManual = false)
            scheduleRetrySync(
                context = applicationContext,
                forceFull = false,
                isManual = false,
                requiresCharging = requiresCharging,
                nextAttempt = retryAttempt + 1,
                delaySeconds = nextDelaySec
            )
            return Result.success()
        }
        val ok = repo.syncToDestinationFolderSuspend(
            forceFullSync = forceFull,
            skipIfCleanAndRecent = false,
            isManualUserTrigger = isManual
        )
        if (ok) return Result.success()
        // If deferred by the mandatory 60s cooldown, schedule a clean wakeup after cooldown without consuming retry attempts.
        val postCooldownMs = repo.getRemainingSyncCooldownMs()
        if (postCooldownMs > 0L) {
            val waitSeconds = ((postCooldownMs + 999L) / 1000L).coerceAtLeast(1L)
            val requiresCharging = shouldRequireChargingForRetry(repo.driveSyncMode.value, isManual)
            scheduleRetrySync(
                context = applicationContext,
                forceFull = forceFull,
                isManual = isManual,
                requiresCharging = requiresCharging,
                nextAttempt = retryAttempt,
                delaySeconds = waitSeconds
            )
            return Result.success()
        }
        val wasThermalPaused = repo.consumeLastSyncThermalPaused()
        if (!isManual && repo.isBatterySaverDeferring()) {
            cancelAllNonChargingWork(applicationContext)
            repo.rescheduleChargingWorkIfPending()
            return Result.success()
        }
        val nextDelaySec = nextRetryDelaySeconds(retryAttempt, thermalPaused = wasThermalPaused)
            ?: return Result.failure()
        val requiresCharging = shouldRequireChargingForRetry(repo.driveSyncMode.value, isManual)
        scheduleRetrySync(
            context = applicationContext,
            forceFull = forceFull,
            isManual = isManual,
            requiresCharging = requiresCharging,
            nextAttempt = retryAttempt + 1,
            delaySeconds = nextDelaySec
        )
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "wadrivesync_periodic_folder_sync"
        private const val ONE_TIME_WORK_NAME = "wadrivesync_one_time_folder_sync"
        private const val DEBOUNCED_WORK_NAME = "wadrivesync_debounced_folder_sync"
        private const val CHARGING_WORK_NAME = "wadrivesync_charging_folder_sync"
        private const val FIVE_MIN_WORK_NAME = "wadrivesync_five_min_folder_sync"
        private const val RETRY_WORK_NAME = "wadrivesync_retry_folder_sync"
        private const val KEY_FORCE_FULL = "force_full"
        private const val KEY_IS_MANUAL = "is_manual"
        private const val KEY_RETRY_ATTEMPT = "retry_attempt"
        private const val MAX_WORKMANAGER_RUN_ATTEMPTS = 4
        @Volatile
        private var lastChargingWorkEnqueuedAtMs: Long = 0L
        private const val CHARGING_ENQUEUE_DEBOUNCE_MS = 5_000L
        private val THERMAL_RETRY_BACKOFF_SECONDS = longArrayOf(45L, 90L, 180L, 360L)
        private val RETRY_BACKOFF_SECONDS = longArrayOf(30L, 120L, 600L)

        internal fun nextRetryDelaySeconds(failedAttemptIndex: Int, thermalPaused: Boolean = false): Long? {
            if (failedAttemptIndex < 0) return null
            val schedule = if (thermalPaused) THERMAL_RETRY_BACKOFF_SECONDS else RETRY_BACKOFF_SECONDS
            if (failedAttemptIndex >= schedule.size) return null
            return schedule[failedAttemptIndex]
        }

        internal fun shouldRequireChargingForRetry(mode: DriveSyncMode, isManual: Boolean): Boolean =
            !isManual && mode == DriveSyncMode.WHEN_CHARGING

        private fun scheduleRetrySync(
            context: Context,
            forceFull: Boolean,
            isManual: Boolean,
            requiresCharging: Boolean,
            nextAttempt: Int,
            delaySeconds: Long
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(requiresCharging)
                .setRequiresBatteryNotLow(!isManual && !requiresCharging)
                .build()
            val request = OneTimeWorkRequestBuilder<FolderSyncWorker>()
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                .setInputData(
                    workDataOf(
                        KEY_FORCE_FULL to forceFull,
                        KEY_IS_MANUAL to isManual,
                        KEY_RETRY_ATTEMPT to nextAttempt
                    )
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                RETRY_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        /**
         * Cancels any legacy periodic or delayed sync work from older app versions so syncing stays
         * strictly event-driven with zero idle wakeup battery drain.
         */
        fun cancelLegacyPeriodicWork(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(DEBOUNCED_WORK_NAME)
        }

        fun cancelAllNonChargingWork(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(DEBOUNCED_WORK_NAME)
            wm.cancelUniqueWork(ONE_TIME_WORK_NAME)
            wm.cancelUniqueWork(FIVE_MIN_WORK_NAME)
            wm.cancelUniqueWork(RETRY_WORK_NAME)
        }

        fun cancelScheduledModeWork(context: Context) {
            lastChargingWorkEnqueuedAtMs = 0L
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(CHARGING_WORK_NAME)
            wm.cancelUniqueWork(FIVE_MIN_WORK_NAME)
            wm.cancelUniqueWork(RETRY_WORK_NAME)
        }

        fun triggerImmediateSync(context: Context, forceFull: Boolean = false, isManual: Boolean = false) {
            if (!isManual) {
                val repo = WADriveSyncRepository.getInstance(context)
                if (!repo.canUploadNow(force = false, reason = "triggerImmediateSync")) {
                    cancelAllNonChargingWork(context)
                    when (repo.driveSyncMode.value) {
                        DriveSyncMode.MANUAL_ONLY -> return
                        DriveSyncMode.WHEN_CHARGING,
                        DriveSyncMode.SCHEDULED_INTERVAL -> scheduleSyncWhenCharging(context, forceFull = forceFull)
                        DriveSyncMode.LIVE_ALWAYS -> Unit
                    }
                    return
                }
            }
            val repo = WADriveSyncRepository.getInstance(context)
            val currentMode = repo.driveSyncMode.value
            val requiresCharging = shouldRequireChargingForRetry(currentMode, isManual)
            val cooldownMs = repo.getRemainingSyncCooldownMs()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(requiresCharging)
                .setRequiresBatteryNotLow(!isManual && !requiresCharging)
                .build()

            val builder = OneTimeWorkRequestBuilder<FolderSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
                .setInputData(
                    workDataOf(
                        KEY_FORCE_FULL to forceFull,
                        KEY_IS_MANUAL to isManual
                    )
                )
            if (cooldownMs > 0L) {
                builder.setInitialDelay(((cooldownMs + 999L) / 1000L).coerceAtLeast(1L), TimeUnit.SECONDS)
            }
            val request = builder.build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        /**
         * Queues sync to run automatically as soon as the device is plugged in and connected.
         * Uses a short 5s enqueue debounce (instead of a permanent boolean) + REPLACE policy so
         * WorkManager always has a live charging-constrained job even if an earlier job finished or was cancelled.
         */
        fun scheduleSyncWhenCharging(context: Context, forceFull: Boolean = false) {
            val nowMs = System.currentTimeMillis()
            if (!forceFull && lastChargingWorkEnqueuedAtMs > 0L && (nowMs - lastChargingWorkEnqueuedAtMs) < CHARGING_ENQUEUE_DEBOUNCE_MS) {
                return
            }
            cancelAllNonChargingWork(context)
            val wm = WorkManager.getInstance(context)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(true)
                .build()

            val request = OneTimeWorkRequestBuilder<FolderSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_FORCE_FULL to forceFull))
                .build()

            wm.enqueueUniqueWork(
                CHARGING_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
            lastChargingWorkEnqueuedAtMs = nowMs
        }

        fun scheduleChargingRetry(context: Context, delaySeconds: Long = 20L, forceFull: Boolean = false) {
            scheduleRetrySync(
                context = context,
                forceFull = forceFull,
                isManual = false,
                requiresCharging = true,
                nextAttempt = 0,
                delaySeconds = delaySeconds.coerceAtLeast(5L)
            )
        }

        /**
         * Batches pending local messages and media and uploads on the user's selected schedule
         * (15 min / 30 min / 1 hour / 2 hours) so rapid bursts within the window coalesce into a single upload.
         */
        fun scheduleIntervalBatchSync(
            context: Context,
            intervalMinutes: Int = 60,
            forceFull: Boolean = false,
            replaceExisting: Boolean = false
        ) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(CHARGING_WORK_NAME)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val safeDelayMinutes = intervalMinutes.coerceIn(5, 240).toLong()
            val request = OneTimeWorkRequestBuilder<FolderSyncWorker>()
                .setInitialDelay(safeDelayMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_FORCE_FULL to forceFull))
                .build()

            wm.enqueueUniqueWork(
                FIVE_MIN_WORK_NAME,
                if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun scheduleFiveMinuteBatchSync(context: Context, forceFull: Boolean = false) {
            scheduleIntervalBatchSync(context = context, intervalMinutes = 5, forceFull = forceFull)
        }
    }
}
