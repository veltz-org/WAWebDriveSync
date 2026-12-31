package com.veltz_org.wadrivesync.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.veltz_org.wadrivesync.sync.FolderSyncWorker

/**
 * Restores foreground keep-alive and watchdog scheduling after reboot or app update while
 * cancelling any legacy periodic background workers.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        val appCtx = context.applicationContext
        FolderSyncWorker.cancelLegacyPeriodicWork(appCtx)
        if (androidx.core.os.UserManagerCompat.isUserUnlocked(appCtx)) {
            ServiceWatchdogWorker.schedule(appCtx)
            KeepAliveForegroundService.ensureRunningIfNeeded(appCtx, action)
        }
    }
}
