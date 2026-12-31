package com.veltz_org.wadrivesync.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import com.veltz_org.wadrivesync.R
import com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService
import com.veltz_org.wadrivesync.service.WhatsAppNotificationListener

enum class PermissionType {
    NOTIFICATION_ACCESS,
    ACCESSIBILITY_SERVICE,
    STORAGE_ACCESS,
    INSTALL_PACKAGES,
    BATTERY_OPTIMIZATION,
    POST_NOTIFICATIONS_PERMISSION,
    CONTACTS_ACCESS
}

@Immutable
data class AppPermissionState(
    val type: PermissionType,
    val title: String,
    val description: String,
    val isGranted: Boolean,
    val usesRuntimeDialog: Boolean = false,
    val isOptional: Boolean = false
)

object PermissionHelper {

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val cn = ComponentName(context, WhatsAppNotificationListener::class.java)
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return flat.split(":").any { componentString ->
            ComponentName.unflattenFromString(componentString) == cn
        }
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val expectedComponent = ComponentName(context, WhatsAppAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        return enabledServices.split(':').any { item ->
            ComponentName.unflattenFromString(item.trim()) == expectedComponent
        }
    }

    fun isStoragePermissionGranted(context: Context): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                Environment.isExternalStorageManager()
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                val readImg = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                readImg
            }
            else -> {
                val readGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                val writeGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                readGranted && writeGranted
            }
        }
    }

    fun isInstallPackagesGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isPostNotificationsGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isContactsPermissionGranted(context: Context): Boolean {
        return ContactsLookupHelper.hasReadContactsPermission(context)
    }

    fun isXiaomiOrHyperOs(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") ||
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")
        ) {
            return true
        }
        return runCatching {
            val sp = Class.forName("android.os.SystemProperties")
            val getMethod = sp.getMethod("get", String::class.java)
            val miuiVer = getMethod.invoke(null, "ro.miui.ui.version.name") as? String
            val hyperVer = getMethod.invoke(null, "ro.mi.os.version.name") as? String
            val hasMiui = miuiVer?.isNotBlank() == true
            val hasHyper = hyperVer?.isNotBlank() == true
            hasMiui || hasHyper
        }.getOrDefault(false)
    }

    fun runtimePermissionsToRequest(): Array<String> {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                arrayOf(
                    Manifest.permission.POST_NOTIFICATIONS,
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                emptyArray()
            }
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            else -> {
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            }
        }
    }

    fun getRequiredPermissions(context: Context): List<AppPermissionState> = getPermissionStates(context)

    fun getPermissionStates(context: Context): List<AppPermissionState> {
        val usesRuntimeStorage = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        val states = mutableListOf(
            AppPermissionState(
                type = PermissionType.BATTERY_OPTIMIZATION,
                title = "Unrestricted Background Sync",
                description = "Prevents Android from putting WADriveSync Web and its embedded WhatsApp Web session to sleep in the background.",
                isGranted = isIgnoringBatteryOptimizations(context)
            ),
            AppPermissionState(
                type = PermissionType.INSTALL_PACKAGES,
                title = "Install App Updates",
                description = "Allows WADriveSync Web to install new APK versions directly from GitHub Releases.",
                isGranted = isInstallPackagesGranted(context),
                isOptional = true
            ),
            AppPermissionState(
                type = PermissionType.STORAGE_ACCESS,
                title = "All Files & Media Access",
                description = "Optional — embedded WhatsApp Web captures inline media automatically without needing WhatsApp folder access.",
                isGranted = isStoragePermissionGranted(context),
                usesRuntimeDialog = usesRuntimeStorage,
                isOptional = true
            )
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            states.add(
                AppPermissionState(
                    type = PermissionType.POST_NOTIFICATIONS_PERMISSION,
                    title = "Service Health & Keep-Alive Notifications",
                    description = "Lets Android show the low-priority keep-alive badge and alert you immediately if a capture service is killed overnight.",
                    isGranted = isPostNotificationsGranted(context),
                    usesRuntimeDialog = true,
                    isOptional = true
                )
            )
        }
        states.add(
            AppPermissionState(
                type = PermissionType.CONTACTS_ACCESS,
                title = "Contacts Phone Lookup",
                description = "Optional — resolves phone numbers for shared WhatsApp contact cards (even old ones) so every shared contact becomes a clickable WhatsApp button.",
                isGranted = isContactsPermissionGranted(context),
                usesRuntimeDialog = true,
                isOptional = true
            )
        )
        return states
    }

    fun isStorageAccessGranted(context: Context): Boolean = isStoragePermissionGranted(context)

    fun areAllRequiredPermissionsGranted(context: Context): Boolean = areAllPermissionsGranted(context)

    fun areAllPermissionsGranted(context: Context): Boolean {
        return getPermissionStates(context)
            .filter { !it.isOptional }
            .all { it.isGranted }
    }

    fun buildSettingsIntent(context: Context, type: PermissionType): Intent {
        return when (type) {
            PermissionType.NOTIFICATION_ACCESS -> buildNotificationListenerSettingsIntent()
            PermissionType.ACCESSIBILITY_SERVICE -> buildAccessibilitySettingsIntent()
            PermissionType.STORAGE_ACCESS -> buildStorageSettingsIntent(context)
            PermissionType.INSTALL_PACKAGES -> buildInstallUnknownAppsIntent(context)
            PermissionType.BATTERY_OPTIMIZATION -> buildBatteryOptimizationIntent(context)
            PermissionType.POST_NOTIFICATIONS_PERMISSION -> buildAppNotificationSettingsIntent(context)
            PermissionType.CONTACTS_ACCESS -> buildAppDetailsSettingsIntent(context)
        }
    }

    fun buildAppNotificationSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            buildAppDetailsSettingsIntent(context)
        }
    }

    /**
     * Opens Android's system notification settings for the installed WhatsApp app so users
     * can silence visual banners/sounds at OS level while keeping incoming notifications
     * readable by NotificationListenerService.
     */
    fun buildWhatsAppNotificationSettingsIntent(context: Context): Intent {
        val pm = context.packageManager
        val waPkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        } ?: "com.whatsapp"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, waPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$waPkg")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun buildMiuiAutostartIntent(context: Context): Intent {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
        )
        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                putExtra("extra_pkgname", context.packageName)
            }
            if (context.packageManager.resolveActivity(intent, 0) != null) {
                return intent
            }
        }
        return buildAppDetailsSettingsIntent(context)
    }

    fun buildMiuiBatterySaverIntent(context: Context): Intent {
        val appLabel = runCatching { context.getString(R.string.app_name) }.getOrDefault("WADriveSync")
        val powerKeeperIntent = Intent().apply {
            component = ComponentName(
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
            )
            putExtra("package_name", context.packageName)
            putExtra("package_label", appLabel)
        }
        if (context.packageManager.resolveActivity(powerKeeperIntent, 0) != null) {
            return powerKeeperIntent
        }
        return buildBatteryOptimizationIntent(context)
    }

    fun buildNotificationListenerSettingsIntent(): Intent {
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    fun buildAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    fun buildAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun buildStorageSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        }
    }

    fun buildInstallUnknownAppsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    @SuppressLint("BatteryLife")
    fun buildBatteryOptimizationIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
    }
}
