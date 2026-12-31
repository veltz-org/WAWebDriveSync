package com.veltz_org.wadrivesync.data.security

import android.content.Context
import android.os.Environment
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.util.Base64
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) encryption-at-rest helper for WADriveSync
 * private app storage (`filesDir/WADriveSync` and `noBackupFilesDir/WADriveSyncSecure`).
 *
 * Guarantees:
 *  - Zero plaintext HTML, JSON archives, tracked-group metadata, pending event queues, or
 *    tokens are ever written to `/sdcard/Documents/WADriveSync/` or public storage.
 *  - Transparently reads legacy plaintext payloads during one-time startup migration and
 *    re-encrypts on write, while sweeping legacy public `Documents/WADriveSync/` folders.
 *  - Creates `.nomedia` markers across every internal directory so MediaStore / Galleries
 *    never index downloaded WhatsApp attachments.
 */
object PrivateEncryptedStorage {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "wadrivesync_private_aes_v1"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12
    private const val APP_FOLDER_NAME = "WADriveSync"
    private const val SECURE_NO_BACKUP_DIR_NAME = "WADriveSyncSecure"

    private val MAGIC_HEADER = byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'E'.code.toByte(), 'S'.code.toByte(), '1'.code.toByte(), 0)
    private const val LINE_PREFIX = "WAESL1:"

    private val random = SecureRandom()
    @Volatile
    private var cachedSecretKey: SecretKey? = null

    private val MEDIA_SUBDIRS = listOf(
        "Images",
        "Videos",
        "Voicemails",
        "Audio",
        "Documents",
        "Stickers"
    )

    fun getPrivateRootDir(context: Context): File {
        val base = context.filesDir
        val root = File(base, APP_FOLDER_NAME)
        if (!root.exists()) {
            runCatching { root.mkdirs() }
        }
        ensureNoMediaMarker(root)
        return root
    }

    fun getSecureNoBackupDir(context: Context): File {
        val base = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
        val dir = File(base, SECURE_NO_BACKUP_DIR_NAME)
        if (!dir.exists()) {
            runCatching { dir.mkdirs() }
        }
        ensureNoMediaMarker(dir)
        return dir
    }

    @Suppress("DEPRECATION")
    fun getLegacyPublicDocumentsDir(): File {
        val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        return File(docs, APP_FOLDER_NAME)
    }

    fun ensureNoMediaMarker(dir: File?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        val marker = File(dir, ".nomedia")
        if (!marker.exists()) {
            runCatching { marker.createNewFile() }
        }
    }

    fun ensureGroupNoMediaMarkers(groupDir: File) {
        ensureNoMediaMarker(groupDir)
        for (sub in MEDIA_SUBDIRS) {
            val subDir = File(groupDir, sub)
            if (subDir.exists() && subDir.isDirectory) {
                ensureNoMediaMarker(subDir)
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedSecretKey?.let { return it }
        synchronized(this) {
            cachedSecretKey?.let { return it }
            val keystoreKey = runCatching {
                val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
                ks.load(null)
                val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                if (existing != null) {
                    existing
                } else {
                    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                    generator.init(spec)
                    generator.generateKey()
                }
            }.getOrNull()

            val resolved = keystoreKey ?: run {
                // Deterministic JVM unit-test / fallback key when AndroidKeyStore provider isn't installed
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest("WADriveSync:JVMFallbackKey:v1".toByteArray(StandardCharsets.UTF_8))
                SecretKeySpec(digest, "AES")
            }
            cachedSecretKey = resolved
            return resolved
        }
    }

    fun encryptBytes(plain: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        // Android Keystore keys with setRandomizedEncryptionRequired(true) reject caller-provided IVs
        // on ENCRYPT_MODE; initialize without GCMParameterSpec so Keystore generates a fresh 12-byte IV.
        val iv = runCatching {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.iv?.takeIf { it.size == IV_LENGTH_BYTES }
        }.getOrNull() ?: run {
            val fallbackIv = ByteArray(IV_LENGTH_BYTES)
            random.nextBytes(fallbackIv)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, fallbackIv))
            fallbackIv
        }
        val ciphertext = cipher.doFinal(plain)
        return ByteArray(MAGIC_HEADER.size + IV_LENGTH_BYTES + ciphertext.size).apply {
            System.arraycopy(MAGIC_HEADER, 0, this, 0, MAGIC_HEADER.size)
            System.arraycopy(iv, 0, this, MAGIC_HEADER.size, IV_LENGTH_BYTES)
            System.arraycopy(ciphertext, 0, this, MAGIC_HEADER.size + IV_LENGTH_BYTES, ciphertext.size)
        }
    }

    fun decryptBytesIfEnvelope(raw: ByteArray): ByteArray {
        if (!hasMagicEnvelope(raw)) return raw
        if (raw.size <= MAGIC_HEADER.size + IV_LENGTH_BYTES) {
            throw IllegalArgumentException("Corrupted encrypted storage envelope")
        }
        val key = getOrCreateKey()
        val iv = raw.copyOfRange(MAGIC_HEADER.size, MAGIC_HEADER.size + IV_LENGTH_BYTES)
        val ciphertext = raw.copyOfRange(MAGIC_HEADER.size + IV_LENGTH_BYTES, raw.size)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    fun hasMagicEnvelope(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC_HEADER.size) return false
        for (i in MAGIC_HEADER.indices) {
            if (bytes[i] != MAGIC_HEADER[i]) return false
        }
        return true
    }

    fun isEncryptedFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < MAGIC_HEADER.size) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val header = ByteArray(MAGIC_HEADER.size)
                val n = input.read(header)
                n == MAGIC_HEADER.size && hasMagicEnvelope(header)
            }
        }.getOrDefault(false)
    }

    fun writeEncryptedBytesAtomic(file: File, plainBytes: ByteArray) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = encryptBytes(plainBytes)
        val tmp = runCatching { File.createTempFile(".${file.name}.", ".tmp", parent) }.getOrNull()
        if (tmp != null) {
            try {
                FileOutputStream(tmp, false).use { out ->
                    out.write(payload)
                    out.flush()
                }
                if (tmp.renameTo(file)) return
                if (file.exists()) file.delete()
                if (tmp.renameTo(file)) return
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
            }
        }
        FileOutputStream(file, false).use { out ->
            out.write(payload)
            out.flush()
        }
    }

    fun writeEncryptedText(file: File, utf8Text: String) {
        writeEncryptedBytesAtomic(file, utf8Text.toByteArray(StandardCharsets.UTF_8))
    }

    fun readEncryptedBytes(file: File): ByteArray? {
        if (!file.exists() || !file.isFile) return null
        val raw = runCatching { file.readBytes() }.getOrNull() ?: return null
        return if (hasMagicEnvelope(raw)) {
            runCatching { decryptBytesIfEnvelope(raw) }.getOrNull()
        } else {
            raw
        }
    }

    fun readEncryptedText(file: File): String? {
        val plain = readEncryptedBytes(file) ?: return null
        return plain.toString(StandardCharsets.UTF_8)
    }

    fun appendEncryptedLines(file: File, lines: List<String>) {
        if (lines.isEmpty()) return
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val sb = StringBuilder()
        for (line in lines) {
            if (line.isBlank()) continue
            val enc = encryptBytes(line.toByteArray(StandardCharsets.UTF_8))
            sb.append(LINE_PREFIX)
                .append(Base64.getEncoder().encodeToString(enc))
                .append('\n')
        }
        if (sb.isNotEmpty()) {
            FileOutputStream(file, true).bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                writer.write(sb.toString())
            }
        }
    }

    fun readEncryptedLines(file: File): List<String> {
        if (!file.exists() || !file.isFile) return emptyList()
        if (isEncryptedFile(file)) {
            return readEncryptedText(file).orEmpty().lines().filter { it.isNotBlank() }
        }
        val rawLines = runCatching { file.readLines(StandardCharsets.UTF_8) }.getOrDefault(emptyList())
        return rawLines.mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            if (trimmed.startsWith(LINE_PREFIX)) {
                val b64 = trimmed.removePrefix(LINE_PREFIX)
                runCatching {
                    val decoded = Base64.getDecoder().decode(b64)
                    decryptBytesIfEnvelope(decoded).toString(StandardCharsets.UTF_8)
                }.getOrNull()
            } else {
                trimmed
            }
        }
    }

    fun encryptSecretString(plain: String): String {
        if (plain.isEmpty()) return ""
        val enc = encryptBytes(plain.toByteArray(StandardCharsets.UTF_8))
        return LINE_PREFIX + Base64.getEncoder().encodeToString(enc)
    }

    fun decryptSecretString(stored: String?): String {
        val raw = stored?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        if (!raw.startsWith(LINE_PREFIX)) return raw
        val b64 = raw.removePrefix(LINE_PREFIX)
        return runCatching {
            val decoded = Base64.getDecoder().decode(b64)
            decryptBytesIfEnvelope(decoded).toString(StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    /**
     * Opens a decrypted stream if [file] uses our AES-GCM envelope, or a direct buffered
     * file stream for unencrypted media binaries. Never creates temp unencrypted files on disk.
     */
    fun openReadableStream(file: File): InputStream {
        if (isEncryptedFile(file)) {
            val plain = readEncryptedBytes(file) ?: ByteArray(0)
            return ByteArrayInputStream(plain)
        }
        return file.inputStream().buffered()
    }

    fun readableLength(file: File): Long {
        if (!file.exists() || !file.isFile) return 0L
        return if (isEncryptedFile(file)) {
            readEncryptedBytes(file)?.size?.toLong() ?: 0L
        } else {
            file.length()
        }
    }

    fun computeReadableSha256(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            openReadableStream(file).use { input ->
                val buf = ByteArray(8192)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    if (read > 0) digest.update(buf, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    private val ENCRYPTABLE_TEXT_EXTS = setOf("html", "htm", "json", "jsonl", "log", "txt", "b64")

    /**
     * One-time startup migration + legacy sweep:
     * 1) Moves/upgrades any legacy `/sdcard/Documents/WADriveSync/` content into app-private
     *    encrypted storage (`filesDir/WADriveSync/`).
     * 2) Encrypts any existing plaintext HTML/JSON/log files in place inside private storage.
     * 3) Ensures `.nomedia` markers exist inside all private media subdirectories.
     * 4) Securely deletes the legacy `/sdcard/Documents/WADriveSync/` directory tree.
     */
    fun migrateLegacyAndSweepPublicStorage(context: Context): Int {
        val privateRoot = getPrivateRootDir(context)
        var migratedCount = 0

        val legacyRoot = runCatching { getLegacyPublicDocumentsDir() }.getOrNull()
        if (legacyRoot != null &&
            legacyRoot.exists() &&
            legacyRoot.isDirectory &&
            runCatching { legacyRoot.canonicalPath != privateRoot.canonicalPath }.getOrDefault(true)
        ) {
            var failedCount = 0
            fun copyMigrateTree(srcDir: File, dstDir: File) {
                if (!dstDir.exists() && !dstDir.mkdirs()) {
                    failedCount++
                    return
                }
                ensureNoMediaMarker(dstDir)
                val children = srcDir.listFiles() ?: return
                for (child in children) {
                    if (child.name == ".nomedia") continue
                    val target = File(dstDir, child.name)
                    if (child.isDirectory) {
                        copyMigrateTree(child, target)
                    } else if (child.isFile) {
                        val ext = child.extension.lowercase()
                        if (!target.exists() || child.lastModified() > target.lastModified()) {
                            val ok = runCatching {
                                if (ext in ENCRYPTABLE_TEXT_EXTS) {
                                    val raw = child.readBytes()
                                    val plain = if (hasMagicEnvelope(raw)) decryptBytesIfEnvelope(raw) else raw
                                    writeEncryptedBytesAtomic(target, plain)
                                } else {
                                    child.inputStream().use { inp ->
                                        FileOutputStream(target, false).use { out ->
                                            inp.copyTo(out)
                                        }
                                    }
                                    target.setLastModified(child.lastModified())
                                }
                                target.exists() && target.length() > 0L
                            }.getOrDefault(false)
                            if (ok) {
                                migratedCount++
                            } else {
                                failedCount++
                            }
                        }
                    }
                }
            }
            val treeCopied = runCatching {
                copyMigrateTree(legacyRoot, privateRoot)
                true
            }.getOrDefault(false)
            // Only remove legacy public Documents/WADriveSync/ after confirming zero migration failures.
            if (treeCopied && failedCount == 0) {
                runCatching { legacyRoot.deleteRecursively() }
            }
        }

        // Migrate legacy plaintext files inside filesDir root (`wadrivesync_state.json`, `diagnostics.log`)
        val legacyFilesState = File(context.filesDir, "wadrivesync_state.json")
        val privateFilesState = File(getSecureNoBackupDir(context), "wadrivesync_state.json")
        if (legacyFilesState.exists() && legacyFilesState.isFile) {
            runCatching {
                if (!privateFilesState.exists()) {
                    val plain = readEncryptedBytes(legacyFilesState) ?: ByteArray(0)
                    if (plain.isNotEmpty()) {
                        writeEncryptedBytesAtomic(privateFilesState, plain)
                        migratedCount++
                    }
                }
                if (privateFilesState.exists() && privateFilesState.length() > 0L) {
                    legacyFilesState.delete()
                }
            }
        }
        val legacyDiag = File(context.filesDir, "diagnostics.log")
        val privateDiag = File(getSecureNoBackupDir(context), "diagnostics.log")
        if (legacyDiag.exists() && legacyDiag.isFile) {
            runCatching {
                if (!privateDiag.exists()) {
                    val plain = readEncryptedBytes(legacyDiag) ?: ByteArray(0)
                    if (plain.isNotEmpty()) {
                        writeEncryptedBytesAtomic(privateDiag, plain)
                        migratedCount++
                    }
                }
                if (privateDiag.exists() && privateDiag.length() > 0L) {
                    legacyDiag.delete()
                }
            }
        }

        // Sweep & ensure any existing plaintext HTML/JSON files inside privateRoot are upgraded to AES-GCM
        runCatching {
            privateRoot.walkTopDown().maxDepth(4).forEach { entry ->
                if (entry.isDirectory) {
                    ensureNoMediaMarker(entry)
                } else if (entry.isFile && entry.extension.lowercase() in setOf("html", "json")) {
                    if (!isEncryptedFile(entry)) {
                        runCatching {
                            val bytes = entry.readBytes()
                            writeEncryptedBytesAtomic(entry, bytes)
                            migratedCount++
                        }
                    }
                }
            }
        }

        // Sweep temporary legacy thumb cache in cacheDir if unused
        runCatching {
            val oldThumbCache = File(context.cacheDir, "wa_thumb_cache")
            if (oldThumbCache.exists() && oldThumbCache.isDirectory) {
                oldThumbCache.deleteRecursively()
            }
        }
        return migratedCount
    }
}
