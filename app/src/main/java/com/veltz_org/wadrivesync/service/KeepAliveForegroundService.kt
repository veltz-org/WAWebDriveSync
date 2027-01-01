package com.veltz_org.wadrivesync.service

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
import androidx.core.app.NotificationCompat
import com.veltz_org.wadrivesync.MainActivity
import com.veltz_org.wadrivesync.R
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.util.PermissionHelper

/**
 * 24/7 sticky foreground monitor service for resilient overnight / Doze WhatsApp capture.
 *
 * Keeps a low-importance foreground channel active while tracking is enabled, listens for
 * screen-on / device-unlock / Doze-exit events to trigger immediate NotificationListener rebind
 * and wake catch-up sync reconciliation, and posts actionable alerts if Notification Access is revoked.
 */
class KeepAliveForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        ensureNotificationChannels(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannels(applicationContext)
        val notif = buildKeepAliveNotification(applicationContext)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID_KEEPALIVE,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID_KEEPALIVE, notif)
            }
        }.onFailure {
            stopSelf()
            isServiceRunning = false
            return START_NOT_STICKY
        }

        if (!shouldRunMonitoringService(applicationContext)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            isServiceRunning = false
            return START_NOT_STICKY
        }

        isServiceRunning = true
        registerWakeUnlockReceiverIfNeeded()
        ServiceWatchdogWorker.schedule(applicationContext)
        runCatching {
            com.veltz_org.wadrivesync.web.WhatsAppWebEngine.ensureStarted(applicationContext)
        }
        val reason = intent?.getStringExtra(EXTRA_START_REASON) ?: "start"
        if (reason != "watchdog") {
            runCatching {
                com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
                    .getInstance(applicationContext)
                    .resumePendingWorkAfterWake("keepalive:$reason")
            }
        }
        return START_STICKY
    }

    @Volatile
    private var wakeUnlockReceiver: android.content.BroadcastReceiver? = null

    private fun registerWakeUnlockReceiverIfNeeded() {
        if (wakeUnlockReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent?) {
                val action = intent?.action ?: return
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                if (action == android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED &&
                    pm?.isDeviceIdleMode == true
                ) {
                    return
                }
                val shortReason = action.substringAfterLast('.')
                runCatching {
                    com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
                        .getInstance(ctx.applicationContext)
                        .resumePendingWorkAfterWake("wake:$shortReason")
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                applicationContext,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            wakeUnlockReceiver = receiver
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (shouldRunMonitoringService(applicationContext)) {
            ServiceWatchdogWorker.schedule(applicationContext)
        }
    }

    override fun onDestroy() {
        wakeUnlockReceiver?.let { receiver ->
            runCatching { applicationContext.unregisterReceiver(receiver) }
        }
        wakeUnlockReceiver = null
        isServiceRunning = false
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var isServiceRunning: Boolean = false

        fun isCurrentlyRunning(): Boolean = isServiceRunning

        private const val CHANNEL_KEEPALIVE = "wadrivesync_keepalive"
        private const val CHANNEL_SERVICE_ALERT = "wadrivesync_service_alert"
        private const val NOTIF_ID_KEEPALIVE = 4101
        private const val NOTIF_ID_NOTIF_ALERT = 4102
        private const val NOTIF_ID_ACCESS_ALERT = 4103
        private const val ALERT_PREFS = "wadrivesync_service_alerts"
        private const val ALERT_THROTTLE_MS = 15 * 60_000L

        fun ensureNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_KEEPALIVE) == null) {
                val keepAlive = NotificationChannel(
                    CHANNEL_KEEPALIVE,
                    "Capture Status",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Quiet status channel for WADriveSync Web."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(keepAlive)
            }
            if (nm.getNotificationChannel(CHANNEL_SERVICE_ALERT) == null) {
                val alert = NotificationChannel(
                    CHANNEL_SERVICE_ALERT,
                    "Capture Service Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts if Android stops Notification Access or Accessibility."
                }
                nm.createNotificationChannel(alert)
            }
        }

        private fun buildKeepAliveNotification(context: Context): Notification {
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, CHANNEL_KEEPALIVE)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("WADriveSync Web")
                .setContentText("Embedded WhatsApp Web monitoring active")
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pendingIntent)
                .build()
        }

        fun stopIfRunning(context: Context) {
            val appCtx = context.applicationContext
            ServiceWatchdogWorker.cancel(appCtx)
            if (!isServiceRunning) return
            runCatching {
                appCtx.stopService(Intent(appCtx, KeepAliveForegroundService::class.java))
            }
            isServiceRunning = false
        }

        private const val EXTRA_START_REASON = "extra_start_reason"

        internal fun shouldRunMonitoringService(context: Context): Boolean {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences("wadrivesync_prefs", Context.MODE_PRIVATE)
            val groupsJson = prefs.getString("tracked_groups_json", null)
                ?: prefs.getString("tracked_groups", null)
            val hasGroups = !groupsJson.isNullOrBlank() && groupsJson.trim() != "[]"
            val setupDone = prefs.getBoolean("setup_completed", false)
            return hasGroups || setupDone
        }

        /**
         * Starts the 24/7 sticky foreground monitor service whenever tracking/permissions are configured,
         * and ensures the 15-minute watchdog worker stays armed.
         */
        fun ensureRunningIfNeeded(context: Context, reason: String = "check"): Boolean {
            val appCtx = context.applicationContext
            if (!shouldRunMonitoringService(appCtx)) {
                stopIfRunning(appCtx)
                return false
            }
            ServiceWatchdogWorker.schedule(appCtx)
            if (isServiceRunning) {
                return true
            }
            return runCatching {
                ensureNotificationChannels(appCtx)
                val intent = Intent(appCtx, KeepAliveForegroundService::class.java).apply {
                    putExtra(EXTRA_START_REASON, reason)
                }
                androidx.core.content.ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrDefault(false)
        }

        fun postServiceAlertIfNeeded(
            context: Context,
            isAccessibility: Boolean,
            detailText: String
        ) {
            val appCtx = context.applicationContext
            if (!PermissionHelper.isPostNotificationsGranted(appCtx)) return
            val repo = WADriveSyncRepository.getInstance(appCtx)
            if (!repo.isSetupCompleted.value && repo.getLatestTrackedGroups().isEmpty()) return

            ensureNotificationChannels(appCtx)
            val alertKey = if (isAccessibility) "last_alert_access" else "last_alert_notif"
            val nowMs = System.currentTimeMillis()
            val prefs = appCtx.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
            val lastShown = prefs.getLong(alertKey, 0L)
            if (nowMs - lastShown < ALERT_THROTTLE_MS) return
            prefs.edit().putLong(alertKey, nowMs).apply()

            val settingsIntent = if (isAccessibility) {
                PermissionHelper.buildAccessibilitySettingsIntent()
            } else {
                PermissionHelper.buildNotificationListenerSettingsIntent()
            }.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val reqCode = if (isAccessibility) NOTIF_ID_ACCESS_ALERT else NOTIF_ID_NOTIF_ALERT
            val pendingSettings = PendingIntent.getActivity(
                appCtx,
                reqCode,
                settingsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = if (isAccessibility) {
                "Open-Chats & Media Reader stopped"
            } else {
                "Background Capture stopped"
            }
            val notif = NotificationCompat.Builder(appCtx, CHANNEL_SERVICE_ALERT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(detailText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detailText))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingSettings)
                .build()
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(reqCode, notif)
            }
        }

        fun clearServiceAlert(context: Context, isAccessibility: Boolean) {
            val appCtx = context.applicationContext
            val id = if (isAccessibility) NOTIF_ID_ACCESS_ALERT else NOTIF_ID_NOTIF_ALERT
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(id)
                val alertKey = if (isAccessibility) "last_alert_access" else "last_alert_notif"
                appCtx.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE).edit()
                    .remove(alertKey)
                    .apply()
            }
        }

        fun postMentionAlertIfNeeded(
            context: Context,
            groupDisplayName: String,
            senderName: String,
            previewText: String,
            mentions: List<String>
        ) {
            val appCtx = context.applicationContext
            if (!PermissionHelper.isPostNotificationsGranted(appCtx)) return
            ensureNotificationChannels(appCtx)
            val openAppIntent = Intent(appCtx, com.veltz_org.wadrivesync.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingOpen = PendingIntent.getActivity(
                appCtx,
                4010,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val mentionTag = mentions.firstOrNull().orEmpty().ifBlank { "Mention" }
            val cleanSender = NotificationParser.stripEmojisForLog(senderName).ifBlank { groupDisplayName }
            val cleanPreview = NotificationParser.cleanBiDi(previewText).take(140)
            val notif = NotificationCompat.Builder(appCtx, CHANNEL_SERVICE_ALERT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("$mentionTag in $groupDisplayName")
                .setContentText("$cleanSender: $cleanPreview")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$cleanSender: $cleanPreview"))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingOpen)
                .build()
            val notifId = 4100 + ((groupDisplayName.hashCode() and 0xFF))
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(notifId, notif)
            }
        }
    }
}
