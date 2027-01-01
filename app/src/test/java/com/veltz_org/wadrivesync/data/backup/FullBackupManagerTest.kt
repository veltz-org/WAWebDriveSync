package com.veltz_org.wadrivesync.data.backup

import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.DriveSyncMode
import com.veltz_org.wadrivesync.data.model.MediaAttachment
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.MessageDetectionMode
import com.veltz_org.wadrivesync.data.model.PendingDocumentRecord
import com.veltz_org.wadrivesync.data.model.PinnedMessageInfo
import com.veltz_org.wadrivesync.data.model.TrackedGroupConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class FullBackupManagerTest {

    @Test
    fun roundTripsSettingsTrackedGroupsMessagesAndPendingDocuments() {
        val original = FullBackupManager.FullBackupPayload(
            schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
            exportedAtMs = 1_700_500_000_000L,
            appVersionName = "1.0.78",
            driveSyncMode = DriveSyncMode.MANUAL_ONLY,
            driveSyncIntervalMinutes = 30,
            messageDetectionMode = MessageDetectionMode.INSTANT,
            messageDetectionIntervalMinutes = 15,
            webAppUrl = "https://script.google.com/macros/s/EXAMPLE_DEPLOYMENT_ID/exec",
            githubToken = "",
            isSetupCompleted = true,
            selectedFolderName = "WADriveSync",
            driveTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AWADriveSync",
            trackedGroups = listOf(
                TrackedGroupConfig(
                    whatsappTitle = "Mom",
                    displayName = "Mom",
                    folderName = "Mom",
                    orderIndex = 0,
                    driveLink = "https://drive.google.com/file/d/EXAMPLE_1/view",
                    pinnedMessage = PinnedMessageInfo("Dinner at 8", "Mom", 1_700_499_000_000L),
                    alwaysAutoSyncImmediate = true,
                    avatarDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ==",
                    avatarUpdatedAtMs = 1_700_498_000_000L
                ),
                TrackedGroupConfig(
                    whatsappTitle = "Study Group",
                    displayName = "Study",
                    folderName = "Study_Group",
                    orderIndex = 1,
                    driveLink = "",
                    pinnedMessage = null,
                    alwaysAutoSyncImmediate = false,
                    isIncognito = true,
                    filters = com.veltz_org.wadrivesync.data.model.GroupFilterConfig(
                        excludeStickers = true,
                        excludeVideos = true,
                        blockedKeywords = listOf("meme", "offtopic")
                    ),
                    customAccentHex = "#0EA5E9"
                )
            ),
            messagesByGroup = mapOf(
                "Mom" to listOf(
                    CapturedMessage(
                        id = "m1",
                        groupName = "Mom",
                        senderName = "You",
                        messageText = "See you soon",
                        timestamp = 1_700_499_500_000L,
                        sourcePackage = "com.whatsapp",
                        isFromSelf = true,
                        attachments = listOf(
                            MediaAttachment(
                                category = MediaCategory.IMAGES,
                                relativePath = "Images/photo.jpg",
                                mimeType = "image/jpeg",
                                fileName = "photo.jpg",
                                driveFileId = "FILE_123"
                            )
                        ),
                        replyToSender = "Mom",
                        replyToText = "Dinner at 8",
                        reactions = "❤️",
                        isEdited = true,
                        isDeleted = false,
                        occurrenceOrdinal = 2
                    )
                )
            ),
            pendingDocuments = listOf(
                PendingDocumentRecord(
                    messageId = "doc-1",
                    groupName = "Study Group",
                    fileName = "notes.pdf",
                    extension = "pdf",
                    metadataText = "2 pages • 140 KB • PDF",
                    timestamp = 1_700_499_800_000L,
                    isFromSelf = false
                )
            )
        )

        val json = FullBackupManager.serializeToJson(original)
        val restored = FullBackupManager.parseFromJson(json)

        assertEquals(original.schemaVersion, restored.schemaVersion)
        assertEquals(original.exportedAtMs, restored.exportedAtMs)
        assertEquals(original.appVersionName, restored.appVersionName)
        assertEquals(DriveSyncMode.MANUAL_ONLY, restored.driveSyncMode)
        assertEquals(30, restored.driveSyncIntervalMinutes)
        assertEquals(MessageDetectionMode.INSTANT, restored.messageDetectionMode)
        assertEquals(15, restored.messageDetectionIntervalMinutes)
        assertEquals(original.webAppUrl, restored.webAppUrl)
        assertEquals(original.selectedFolderName, restored.selectedFolderName)
        assertEquals(original.driveTreeUri, restored.driveTreeUri)
        assertEquals(original.trackedGroups, restored.trackedGroups)
        assertEquals(original.messagesByGroup, restored.messagesByGroup)
        assertEquals(original.pendingDocuments, restored.pendingDocuments)

        val fileName = FullBackupManager.defaultBackupFileName(1_700_000_000_000L, ZoneOffset.UTC)
        assertTrue(fileName.startsWith("WADriveSync-Backup-20231114-"))
        assertTrue(fileName.endsWith(".json"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyOrInvalidBackupJson() {
        FullBackupManager.parseFromJson("{}")
    }

    @Test
    fun roundTripsExtendedV2SettingsAndPartialGroupBackups() {
        val fullV2 = FullBackupManager.FullBackupPayload(
            schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
            backupType = FullBackupManager.BACKUP_TYPE_FULL,
            exportedAtMs = 1_700_600_000_000L,
            appVersionName = "1.0.116",
            preferInAppViewer = false,
            appAccentPreset = com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP,
            syncThemeToDrive = true,
            customAccentHex = "#EAB308",
            customBackgroundHex = "#166534",
            customCardHex = "#B91C1C",
            customTextHex = "#F8FAFC",
            selectedFolderName = "My Drive/WADriveSync",
            driveSubfolderName = "WADriveSync",
            driveTreeUri = "content://tree/1",
            recentObservedChatTitles = listOf("Family", "Work"),
            cachedDriveUrlsJson = "{\"Family/messages.html\":\"https://drive.google.com/file/d/ABC/view\"}",
            cachedFileHashesJson = "{\"Family/messages.html\":\"deadbeef\"}",
            trackedGroups = listOf(
                TrackedGroupConfig(
                    whatsappTitle = "Family",
                    displayName = "My Family",
                    folderName = "Family",
                    orderIndex = 0,
                    alwaysAutoSyncImmediate = true,
                    lastIconHash = "hash_123"
                )
            )
        )
        val restoredFull = FullBackupManager.parseFromJson(FullBackupManager.serializeToJson(fullV2))
        assertEquals(FullBackupManager.BACKUP_TYPE_FULL, restoredFull.backupType)
        assertEquals(false, restoredFull.preferInAppViewer)
        assertEquals(com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP, restoredFull.appAccentPreset)
        assertEquals(true, restoredFull.syncThemeToDrive)
        assertEquals("#EAB308", restoredFull.customAccentHex)
        assertEquals("#166534", restoredFull.customBackgroundHex)
        assertEquals("#B91C1C", restoredFull.customCardHex)
        assertEquals("#F8FAFC", restoredFull.customTextHex)

        // Security: invalid CSS injection color strings are stripped on parse
        val dirtyColorsJson = """
            {
              "schemaVersion": 2,
              "backupType": "full",
              "exportedAtMs": 1700600000000,
              "settings": {
                "customBackgroundHex": "red; } body{display:none}",
                "customCardHex": "javascript:alert(1)",
                "customTextHex": "#abcdef"
              },
              "trackedGroups": [],
              "messagesByGroup": {},
              "pendingDocuments": []
            }
        """.trimIndent()
        val parsedDirty = FullBackupManager.parseFromJson(dirtyColorsJson)
        assertEquals(null, parsedDirty.customBackgroundHex)
        assertEquals(null, parsedDirty.customCardHex)
        assertEquals("#ABCDEF", parsedDirty.customTextHex)

        // Legacy backup with bwOutlines=true + default preset migrates cleanly to WHATSAPP
        val legacyBwJson = """
            {
              "schemaVersion": 2,
              "backupType": "full",
              "exportedAtMs": 1700600000000,
              "settings": {
                "appAccentPreset": "default",
                "bwOutlines": true
              },
              "trackedGroups": [],
              "messagesByGroup": {},
              "pendingDocuments": []
            }
        """.trimIndent()
        val migratedLegacy = FullBackupManager.parseFromJson(legacyBwJson)
        assertEquals(com.veltz_org.wadrivesync.data.model.AppAccentPreset.WHATSAPP, migratedLegacy.appAccentPreset)
        assertEquals(true, migratedLegacy.syncThemeToDrive)
        assertEquals("WADriveSync", restoredFull.driveSubfolderName)
        assertEquals(listOf("Family", "Work"), restoredFull.recentObservedChatTitles)
        assertEquals(fullV2.cachedDriveUrlsJson, restoredFull.cachedDriveUrlsJson)
        assertEquals(fullV2.cachedFileHashesJson, restoredFull.cachedFileHashesJson)
        assertEquals("hash_123", restoredFull.trackedGroups.single().lastIconHash)

        val partial = FullBackupManager.FullBackupPayload(
            schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
            backupType = FullBackupManager.BACKUP_TYPE_GROUPS,
            exportedAtMs = 1_700_600_000_000L,
            trackedGroups = fullV2.trackedGroups,
            messagesByGroup = mapOf(
                "Family" to listOf(
                    CapturedMessage(
                        id = "g-msg-1",
                        groupName = "Family",
                        senderName = "Mom",
                        messageText = "Hello",
                        timestamp = 1_700_599_000_000L,
                        sourcePackage = "com.whatsapp"
                    )
                )
            )
        )
        val restoredPartial = FullBackupManager.parseFromJson(FullBackupManager.serializeToJson(partial))
        assertEquals(FullBackupManager.BACKUP_TYPE_GROUPS, restoredPartial.backupType)
        assertEquals(1, restoredPartial.trackedGroups.size)
        assertEquals(1, restoredPartial.messagesByGroup["Family"]?.size)

        val singleFile = FullBackupManager.defaultGroupBackupFileName("My Family!", 1_700_000_000_000L, ZoneOffset.UTC)
        assertTrue(singleFile.startsWith("WADriveSync-Group-My_Family-"))
        assertTrue(singleFile.endsWith(".json"))

        val multiFile = FullBackupManager.defaultSelectedGroupsBackupFileName(3, 1_700_000_000_000L, ZoneOffset.UTC)
        assertTrue(multiFile.startsWith("WADriveSync-Groups-3-"))
        assertTrue(multiFile.endsWith(".json"))
    }

    @Test
    fun crossAppTransferPreservesAppsScriptFolderAndIsolatesGithubToken() {
        val payload = FullBackupManager.FullBackupPayload(
            schemaVersion = FullBackupManager.CURRENT_SCHEMA_VERSION,
            backupType = FullBackupManager.BACKUP_TYPE_FULL,
            exportedAtMs = 1_700_700_000_000L,
            appVersionName = "1.0.170",
            sourceAppId = "com.veltz_org.wadrivesync",
            webAppUrl = "https://script.google.com/macros/s/AKfycb_transfer_test/exec",
            githubToken = "ghp_classic_private_token_1234567890",
            selectedFolderName = "WADriveSync",
            driveSubfolderName = "WADriveSync",
            cachedDriveUrlsJson = """{"Family":"https://drive.google.com/drive/folders/abc"}""",
            cachedFileHashesJson = """{"index.html":"deadbeef"}""",
            trackedGroups = listOf(
                TrackedGroupConfig(
                    whatsappTitle = "Family",
                    displayName = "My Family",
                    folderName = "Family",
                    orderIndex = 0
                )
            )
        )
        val parsed = FullBackupManager.parseFromJson(FullBackupManager.serializeToJson(payload))
        assertEquals("com.veltz_org.wadrivesync", parsed.sourceAppId)
        assertEquals("https://script.google.com/macros/s/AKfycb_transfer_test/exec", parsed.webAppUrl)
        assertEquals("WADriveSync", parsed.selectedFolderName)
        assertEquals(payload.cachedDriveUrlsJson, parsed.cachedDriveUrlsJson)
        assertEquals(payload.cachedFileHashesJson, parsed.cachedFileHashesJson)

        // Same-app restore allows GitHub token; cross-app WADriveSync -> WAWebDriveSync isolates it
        assertTrue(FullBackupManager.shouldImportGithubToken("com.veltz_org.wadrivesync", "com.veltz_org.wadrivesync"))
        assertTrue(FullBackupManager.shouldImportGithubToken("com.veltz_org.wawebdrivesync", "com.veltz_org.wawebdrivesync"))
        assertTrue(!FullBackupManager.shouldImportGithubToken("com.veltz_org.wadrivesync", "com.veltz_org.wawebdrivesync"))
        assertTrue(!FullBackupManager.shouldImportGithubToken("", "com.veltz_org.wawebdrivesync"))
        assertTrue(FullBackupManager.shouldImportGithubToken("", "com.veltz_org.wadrivesync"))
        assertEquals("_wa_transfer_backup.json", FullBackupManager.TRANSFER_BACKUP_FILE_NAME)
    }
}
