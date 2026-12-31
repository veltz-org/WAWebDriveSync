package com.veltz_org.wadrivesync.util

import android.content.Context
import com.veltz_org.wadrivesync.BuildConfig
import com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage
import com.veltz_org.wadrivesync.service.NotificationParser
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight, privacy-safe crash and handled-error logger that persists uncaught
 * exceptions and critical background errors to `filesDir/crash_log.txt` (rolling 64 KB cap)
 * with PII redaction and zero emojis.
 */
object CrashLogger {

    private const val CRASH_LOG_FILE_NAME = "crash_log.txt"
    private const val MAX_LOG_BYTES = 64 * 1024
    private const val MAX_STACK_LINES = 28
    private val lock = Any()

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(lock) {
            if (installed) return
            val appContext = context.applicationContext
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    writeEntry(
                        context = appContext,
                        level = "CRASH",
                        tag = thread.name.ifBlank { "main" },
                        detail = throwable.message ?: throwable::class.java.simpleName,
                        throwable = throwable
                    )
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun logHandledError(
        context: Context,
        tag: String,
        detail: String,
        throwable: Throwable? = null
    ) {
        runCatching {
            writeEntry(
                context = context.applicationContext,
                level = "ERROR",
                tag = tag,
                detail = detail,
                throwable = throwable
            )
        }
    }

    fun readCrashLogText(context: Context): String {
        val file = File(PrivateEncryptedStorage.getSecureNoBackupDir(context.applicationContext), CRASH_LOG_FILE_NAME)
        return synchronized(lock) {
            if (!file.exists()) "" else PrivateEncryptedStorage.readEncryptedText(file).orEmpty()
        }
    }

    fun getCrashEntryCount(context: Context): Int {
        val text = readCrashLogText(context)
        if (text.isBlank()) return 0
        return text.lineSequence().count { it.startsWith("=== [CRASH]") || it.startsWith("=== [ERROR]") }
    }

    fun clearCrashLog(context: Context) {
        val file = File(PrivateEncryptedStorage.getSecureNoBackupDir(context.applicationContext), CRASH_LOG_FILE_NAME)
        synchronized(lock) {
            runCatching {
                if (file.exists()) file.delete()
                val legacy = File(context.applicationContext.filesDir, CRASH_LOG_FILE_NAME)
                if (legacy.exists()) legacy.delete()
            }
        }
    }

    internal fun formatEntry(
        level: String,
        tag: String,
        detail: String,
        throwable: Throwable?,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
        val safeTag = NotificationParser.stripEmojisForLog(tag.trim().ifBlank { "app" }).take(40)
        val safeDetail = NotificationParser.stripEmojisForLog(
            NotificationParser.redactSensitiveForLog(detail)
        ).replace('\r', ' ').replace('\n', ' ').take(300)

        return buildString {
            append("=== [").append(level).append("] ").append(stamp)
            append(" v").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")")
            append(" [").append(safeTag).append("] ===\n")
            if (safeDetail.isNotBlank()) {
                append(safeDetail).append('\n')
            }
            if (throwable != null) {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stackLines = sw.toString()
                    .lineSequence()
                    .take(MAX_STACK_LINES)
                    .map { line ->
                        NotificationParser.stripEmojisForLog(NotificationParser.redactSensitiveForLog(line))
                    }
                    .joinToString("\n")
                if (stackLines.isNotBlank()) {
                    append(stackLines).append('\n')
                }
            }
            append('\n')
        }
    }

    private fun writeEntry(
        context: Context,
        level: String,
        tag: String,
        detail: String,
        throwable: Throwable?
    ) {
        val file = File(PrivateEncryptedStorage.getSecureNoBackupDir(context.applicationContext), CRASH_LOG_FILE_NAME)
        val entry = formatEntry(level = level, tag = tag, detail = detail, throwable = throwable)
        synchronized(lock) {
            val existing = if (file.exists()) {
                PrivateEncryptedStorage.readEncryptedText(file).orEmpty()
            } else {
                ""
            }
            var combined = entry + existing
            if (combined.length > MAX_LOG_BYTES) {
                combined = combined.take(MAX_LOG_BYTES)
                val lastNewline = combined.lastIndexOf('\n')
                if (lastNewline > 0) {
                    combined = combined.substring(0, lastNewline + 1)
                }
            }
            PrivateEncryptedStorage.writeEncryptedText(file, combined)
        }
    }
}
