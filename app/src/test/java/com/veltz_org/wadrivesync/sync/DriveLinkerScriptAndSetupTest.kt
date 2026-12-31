package com.veltz_org.wadrivesync.sync

import com.veltz_org.wadrivesync.BuildConfig
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.ui.components.AppsScriptSetupTab
import com.veltz_org.wadrivesync.ui.components.resolveInitialAppsScriptSetupTab
import com.veltz_org.wadrivesync.ui.screens.SetupWizardStep
import com.veltz_org.wadrivesync.ui.screens.resolveInitialSetupWizardStep
import com.veltz_org.wadrivesync.ui.screens.resolveNextIncompleteWizardStep
import com.veltz_org.wadrivesync.ui.screens.shouldShowSetupWizardInSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset

class DriveLinkerScriptAndSetupTest {

    @Test
    fun canonicalScriptLoadedByAppMatchesRepoAssetByteForByte() {
        val repoAssetFile = listOf(
            File("app/src/main/assets/${DriveLinkerScript.FILE_NAME}"),
            File("src/main/assets/${DriveLinkerScript.FILE_NAME}")
        ).firstOrNull { it.exists() && it.isFile }
        assertNotNull("Expected canonical ${DriveLinkerScript.FILE_NAME} asset file in repo", repoAssetFile)

        val expectedBytes = repoAssetFile!!.readBytes()
        val loadedScript = DriveLinkerScript.loadCanonicalScript(null)
        val loadedBytes = loadedScript.toByteArray(StandardCharsets.UTF_8)

        assertEquals(
            "Loaded script must be byte-for-byte identical to app/src/main/assets/${DriveLinkerScript.FILE_NAME}",
            expectedBytes.toList(),
            loadedBytes.toList()
        )
        assertEquals(loadedScript, DriveLinkerScript.SCRIPT_CONTENT)

        // Verify all required functions, version constant, ping endpoint, and quote-jump protections exist
        assertTrue(loadedScript.contains("var SCRIPT_VERSION = '${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}';"))
        assertTrue(loadedScript.contains("function syncDriveLinks()"))
        assertTrue(loadedScript.contains("function installWADriveSyncTrigger()"))
        assertTrue(loadedScript.contains("function doGet(e)"))
        assertTrue(loadedScript.contains("function handlePingJson_(forceRefresh)"))
        assertTrue(loadedScript.contains("action === 'ping'"))
        assertTrue(loadedScript.contains("data-jump-target"))
        assertTrue(loadedScript.contains("quote-box"))
        assertTrue(loadedScript.contains("quote-sender"))
        assertTrue(loadedScript.contains("quote-text"))
        assertEquals("https://script.google.com/home/start", DriveLinkerScript.APPS_SCRIPT_START_URL)
    }

    @Test
    fun pingResponseParserHandlesSuccessOutdatedMissingFolderInvalidUrlAndPermissionErrors() {
        val validUrl = "https://script.google.com/macros/s/AKfycbTestDeployment123/exec"
        assertNull(DriveLinkerScript.validateWebAppUrlFormat(validUrl))
        assertEquals("$validUrl?action=ping&refresh=1", DriveLinkerScript.buildPingUrl(validUrl))

        // 1. Success with matching version and detected Drive folder
        val successJson = """
            {
              "ok": true,
              "app": "WADriveSync",
              "scriptVersion": "${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}",
              "fastApi": true,
              "rootFound": true,
              "rootName": "WADriveSync",
              "rootId": "folder_abc",
              "indexFound": true,
              "groupCount": 4
            }
        """.trimIndent()
        val verified = DriveLinkerScript.parsePingResponse(validUrl, 200, successJson)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.VERIFIED, verified.status)
        assertTrue(verified.isSuccess)
        assertEquals("WADriveSync", verified.rootFolderName)
        assertEquals(4, verified.groupCount)
        assertTrue(verified.fastApiEnabled)
        assertTrue(verified.message.contains("Verified v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}"))

        // 2. Outdated script version mismatch (strictly older)
        val outdatedJson = """
            {
              "ok": true,
              "scriptVersion": "1.0.99",
              "rootFound": true,
              "rootName": "WADriveSync"
            }
        """.trimIndent()
        val outdated = DriveLinkerScript.parsePingResponse(validUrl, 200, outdatedJson)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.OUTDATED, outdated.status)
        assertFalse(outdated.isSuccess)
        assertEquals("1.0.99", outdated.deployedVersion)
        assertTrue(outdated.message.contains("Outdated script"))

        // 2b. Newer deployed script is treated as backward-compatible VERIFIED (never downgraded)
        val newerJson = """
            {
              "ok": true,
              "scriptVersion": "1.0.199",
              "protocolVersion": 2,
              "minCompatAppVersion": "1.0.100",
              "fastApi": true,
              "rootFound": true,
              "rootName": "WADriveSync",
              "groupCount": 6
            }
        """.trimIndent()
        val newerVerified = DriveLinkerScript.parsePingResponse(validUrl, 200, newerJson)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.VERIFIED, newerVerified.status)
        assertTrue(newerVerified.isSuccess)
        assertEquals("1.0.199", newerVerified.deployedVersion)
        assertTrue(newerVerified.message.contains("compatible", ignoreCase = true))

        // 2c. Older script versions (< 1.0.137, including legacy 1.0.117 and 1.0.136) MUST flag OUTDATED so updater forces upgrade
        val old117Json = """
            {
              "ok": true,
              "scriptVersion": "1.0.117",
              "protocolVersion": 2,
              "fastApi": true,
              "rootFound": true,
              "rootName": "WADriveSync",
              "groupCount": 5,
              "scriptId": "proj_old_117",
              "editorUrl": "https://script.google.com/home/projects/proj_old_117/edit"
            }
        """.trimIndent()
        val old117Result = DriveLinkerScript.parsePingResponse(validUrl, 200, old117Json)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.OUTDATED, old117Result.status)
        assertFalse(old117Result.isSuccess)
        assertTrue(old117Result.updateAvailable)
        assertEquals("1.0.117", old117Result.deployedVersion)
        assertEquals("https://script.google.com/home/projects/proj_old_117/edit", old117Result.editorUrl)
        assertTrue(old117Result.message.contains("Outdated script", ignoreCase = true))
        assertTrue(old117Result.message.contains(DriveLinkerScript.CANONICAL_SCRIPT_VERSION))

        val old136Json = """
            {
              "ok": true,
              "scriptVersion": "1.0.136",
              "protocolVersion": 2,
              "fastApi": true,
              "rootFound": true,
              "rootName": "WADriveSync",
              "groupCount": 5
            }
        """.trimIndent()
        val old136Result = DriveLinkerScript.parsePingResponse(validUrl, 200, old136Json)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.OUTDATED, old136Result.status)
        assertFalse(old136Result.isSuccess)
        assertTrue(old136Result.updateAvailable)

        // 2d. Google Workspace /a/macros/<domain>/s/.../exec Web App URL validates cleanly with v1.0.137
        val workspaceUrl = "https://script.google.com/a/macros/example.org/s/AKfycbWorkspace123/exec"
        assertNull(DriveLinkerScript.validateWebAppUrlFormat(workspaceUrl))
        val wsVerified = DriveLinkerScript.parsePingResponse(workspaceUrl, 200, successJson)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.VERIFIED, wsVerified.status)

        // Semantic version comparison checks
        assertTrue(DriveLinkerScript.compareScriptVersions("1.0.99", "1.0.123") < 0)
        assertEquals(0, DriveLinkerScript.compareScriptVersions("1.0.123", "v1.0.123"))
        assertTrue(DriveLinkerScript.compareScriptVersions("1.0.125", "1.0.123") > 0)
        assertTrue(DriveLinkerScript.compareScriptVersions("1.1.0", "1.0.999") > 0)
        assertTrue(DriveLinkerScript.compareScriptVersions(null, "1.0.123") < 0)

        // 3. Legacy script (returns HTML page instead of JSON for ?action=ping)
        val legacyHtml = "<!DOCTYPE html><html><head><title>WADriveSync</title></head><body>...</body></html>"
        val legacy = DriveLinkerScript.parsePingResponse(validUrl, 200, legacyHtml)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.OUTDATED, legacy.status)
        assertTrue(legacy.message.contains("outdated", ignoreCase = true))

        // 4. Missing Drive folder (rootFound == false)
        val missingFolderJson = """
            {
              "ok": true,
              "scriptVersion": "${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}",
              "rootFound": false
            }
        """.trimIndent()
        val missingFolder = DriveLinkerScript.parsePingResponse(validUrl, 200, missingFolderJson)
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.MISSING_FOLDER, missingFolder.status)
        assertTrue(missingFolder.message.contains("ROOT_WA_FOLDER_ID"))

        // 5. Permission error (Google Sign-In redirect / restricted deployment access)
        val permErr = DriveLinkerScript.parsePingResponse(
            url = validUrl,
            httpCode = 200,
            responseBody = "<html><title>Sign in - Google Accounts</title></html>",
            finalUrl = "https://accounts.google.com/ServiceLogin?continue=..."
        )
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.PERMISSION_ERROR, permErr.status)
        assertTrue(permErr.message.contains("Anyone", ignoreCase = true))

        // 6. Invalid URLs (editor link, /dev link, blank, HTTP 404)
        val editorErr = DriveLinkerScript.parsePingResponse(
            url = "https://script.google.com/d/12345/edit",
            httpCode = 200,
            responseBody = ""
        )
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.INVALID_URL, editorErr.status)
        assertTrue(editorErr.message.contains("/exec"))

        val devErr = DriveLinkerScript.parsePingResponse(
            url = "https://script.google.com/macros/s/AKfycbTest/dev",
            httpCode = 200,
            responseBody = ""
        )
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.INVALID_URL, devErr.status)
        assertTrue(devErr.message.contains("/dev"))

        val notFound = DriveLinkerScript.parsePingResponse(validUrl, 404, "Not Found")
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.INVALID_URL, notFound.status)
    }

    @Test
    fun setupWizardStepProgressionAndValidationAdvanceCleanlyThroughAllSteps() {
        // Fresh user starts on SAF Drive folder step (no Google Sign-In)
        assertEquals(
            SetupWizardStep.DRIVE_FOLDER,
            resolveInitialSetupWizardStep(
                hasFolder = false,
                whatsAppWebLinked = false,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )

        // Step-by-step progression: Folder -> WhatsApp Web -> Battery -> Script -> Complete (null)
        assertEquals(
            SetupWizardStep.WHATSAPP_WEB,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.DRIVE_FOLDER,
                hasFolder = true,
                whatsAppWebLinked = false,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.BATTERY,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.WHATSAPP_WEB,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = false,
                hasWebAppUrl = false
            )
        )
        assertEquals(
            SetupWizardStep.APPS_SCRIPT,
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.BATTERY,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = false
            )
        )
        assertNull(
            resolveNextIncompleteWizardStep(
                current = SetupWizardStep.APPS_SCRIPT,
                hasFolder = true,
                whatsAppWebLinked = true,
                batteryGranted = true,
                hasWebAppUrl = true
            )
        )
    }

    @Test
    fun autoUpdateEndpointsSplitSetupTabsAndPrivacyXssProtectionsAreEnforced() {
        val script = DriveLinkerScript.SCRIPT_CONTENT
        assertEquals("2.0.1", BuildConfig.VERSION_NAME)
        assertEquals("1.0.169", DriveLinkerScript.CANONICAL_SCRIPT_VERSION)
        assertEquals("1.0.139", DriveLinkerScript.MIN_COMPAT_SCRIPT_VERSION)
        assertEquals(2, DriveLinkerScript.SCRIPT_PROTOCOL_VERSION)
        assertEquals(
            "ghp_AbCdEf123456",
            com.veltz_org.wadrivesync.updater.AppUpdater.normalizeGithubToken("  \"Bearer ghp_AbCdEf\n 123456\"  ")
        )
        assertTrue(DriveLinkerScript.CANONICAL_SCRIPT_SHA256.length == 64)
        assertTrue(DriveLinkerScript.isCanonicalScriptMatch(script))
        assertFalse(DriveLinkerScript.isCanonicalScriptMatch("var SCRIPT_VERSION = '1.0.0';"))
        // v1.0.131 per-version compatibility, zero .gs Drive writes, downgrade guard, Incognito safeguard, no-zoom Web App lock, Drive/GAS visual parity & 100+ group scaling
        assertTrue(script.contains("maximum-scale=1.0, user-scalable=no"))
        assertTrue(script.contains("__waInstallNoZoomGuard"))
        assertTrue(script.contains("gesturestart"))
        assertTrue(script.contains("touch-action:pan-x pan-y !important"))
        assertTrue(script.contains("var SCRIPT_PROTOCOL_VERSION = 2;"))
        assertTrue(script.contains("var MIN_COMPAT_APP_VERSION = '1.0.100';"))
        assertTrue(script.contains("matchedAppVersion: SCRIPT_VERSION"))
        assertTrue(script.contains("function compareSemver_(a, b)"))
        assertTrue(script.contains("downgradeBlocked"))
        assertTrue(script.contains("var VIEW_CACHE_PREFIX = 'wa_view_v17:';"))
        assertTrue(script.contains("var VIEW_HOT_PREFIX = 'wa_view_hot_v18:';"))
        assertTrue(script.contains("var VIEW_HOT_CACHE_TTL_SEC = 180;"))
        assertTrue(script.contains("CLIENT_VIEW_TTL_MS = 120000"))
        assertTrue(script.contains("scheduleIdlePrefetchTopGroups"))
        assertTrue(script.contains("pointerenter"))
        assertTrue(script.contains("rel=\"preconnect\" href=\"https://lh3.googleusercontent.com\""))
        assertTrue(script.contains("wa-spa-loading-pill"))
        assertTrue(script.contains("function stripIncognitoCardsForWebApp_(html)"))
        assertTrue(script.contains("var LINK_CURSOR_PROPS_PREFIX = 'wa_link_cursor_v1:';"))
        assertTrue(script.contains("var DRIVE_API_MAX_RETRIES = 4;"))
        assertTrue(script.contains("function buildGroupPathsBucket_(pathToUrl)"))
        assertTrue(script.contains("function computeGroupLinksSignatureFromBucket_(groupPrefix, bucket)"))
        assertTrue(script.contains("function orderHtmlItemsForResume_(items, resumeFileId, getIdFn)"))
        assertTrue(script.contains("function loadLinkResumeCursor_(props, cacheScope)"))
        assertTrue(script.contains("function saveLinkResumeCursor_(props, cacheScope, nextFileId)"))
        assertTrue(script.contains("userratelimitexceeded"))
        assertTrue(script.contains("Math.random()"))
        assertTrue(script.contains("errorCount"))
        assertTrue(script.contains("remainingCount"))
        assertTrue(script.contains("durationMs"))
        assertTrue(script.contains("(isScoped || fastTimedOut) ? null : allDiscoveredFastIds"))
        assertTrue(script.contains("curHrefMatch && curHrefVal === escapedUrl && hasTarget && hasRel"))
        // Fixed-viewport GAS iframe container + SVG back arrow + cross-platform font stack
        assertTrue(script.contains("position:fixed;inset:0;width:100%;height:100%;"))
        assertTrue(script.contains("\"Apple Color Emoji\",\"Segoe UI Emoji\",\"Noto Color Emoji\""))
        assertFalse(script.contains("&larr;"))

        // Remote trigger/sync handlers, zero .gs Drive writes, and archive scaling guards in canonical script
        assertTrue(script.contains("function doPost(e)"))
        assertTrue(script.contains("function handleAutoUpdateJson_(incomingScriptSource, expectedVersion)"))
        assertTrue(script.contains("manualUpdateRequired"))
        assertTrue(script.contains("function isIgnoredArchiveFileName_(name)"))
        assertFalse(script.contains("function trySelfUpdateProjectContent_"))
        assertFalse(script.contains("function readCanonicalScriptFromDriveFolder_"))
        assertFalse(script.contains("rootFolder.createFile("))
        assertFalse(script.contains("CANONICAL_SCRIPT_FILE_NAME"))
        assertTrue(script.contains("function handleInstallTriggerJson_()"))
        assertTrue(script.contains("function handleRunSyncNowJson_(targetGroups)"))
        assertTrue(script.contains("function syncDriveLinksForGroups_(targetGroups)"))
        assertTrue(script.contains("function buildDriveUrlLookupIndex_(pathToUrl)"))
        assertTrue(script.contains("function executeDriveApiWithBackoff_(fn)"))
        assertTrue(script.contains("service error"))
        assertFalse(script.contains("setTrashed(true)"))
        assertTrue(script.contains("function isIgnoredArchiveFolderName_(name)"))
        assertTrue(script.contains("lower === 'group icons'"))
        assertTrue(script.contains("var MAX_SYNC_RUNTIME_MS = 240000;"))
        assertTrue(script.contains("var LINK_STATE_PROPS_PREFIX = 'wa_link_state_v1:';"))
        assertTrue(script.contains("var ROOT_FOLDER_ID_PROP_KEY = 'wa_root_folder_id';"))
        assertTrue(script.contains("function computeGroupLinksSignature_(groupPrefix, pathToUrl)"))
        assertTrue(script.contains("Waiting for this message"))

        // Apps Script setup always starts cleanly on Step/Tab 1 (SAF Drive Folder) and Settings hides completed wizard
        assertEquals(AppsScriptSetupTab.SAF_DRIVE_FOLDER, resolveInitialAppsScriptSetupTab())
        assertEquals(0, resolveInitialAppsScriptSetupTab().index)
        assertTrue(shouldShowSetupWizardInSettings(isSetupCompleted = false))
        assertFalse(shouldShowSetupWizardInSettings(isSetupCompleted = true))

        val validUrl = "https://script.google.com/macros/s/AKfycbTestDeployment123/exec"
        val ver = DriveLinkerScript.CANONICAL_SCRIPT_VERSION
        assertEquals(
            "$validUrl?action=auto_update&expectedVersion=$ver&refresh=1",
            DriveLinkerScript.buildActionUrl(validUrl, "auto_update", ver)
        )
        assertEquals(
            "$validUrl?action=run_sync&expectedVersion=$ver&groups=Family&refresh=1",
            DriveLinkerScript.buildActionUrl(validUrl, "run_sync", ver, listOf("Family"))
        )

        val autoUpdatedJson = """
            {
              "ok": true,
              "app": "WADriveSync",
              "scriptVersion": "$ver",
              "autoUpdated": true,
              "triggerInstalled": true,
              "scriptFileInDrive": true,
              "driveScriptVersion": "$ver",
              "scriptId": "proj_123",
              "editorUrl": "https://script.google.com/home/projects/proj_123/edit",
              "fastApi": true,
              "rootFound": true,
              "rootName": "WADriveSync",
              "indexFound": true,
              "groupCount": 10
            }
        """.trimIndent()
        val parsed = DriveLinkerScript.parsePingResponse(validUrl, 200, autoUpdatedJson)
        assertTrue(parsed.isSuccess)
        assertTrue(parsed.autoUpdated)
        assertTrue(parsed.triggerInstalled)
        assertTrue(parsed.scriptFileInDrive)
        assertEquals(ver, parsed.driveScriptVersion)
        assertEquals("proj_123", parsed.scriptId)
        assertEquals("https://script.google.com/home/projects/proj_123/edit", parsed.editorUrl)
        assertTrue(parsed.message.contains("Auto-updated & Verified v$ver"))

        // Split 4-tab setup structure with distinct labels
        val tabs = AppsScriptSetupTab.entries
        assertEquals(4, tabs.size)
        assertEquals(4, tabs.map { it.label }.distinct().size)

        // Privacy & XSS checks: no hardcoded personal Drive folder ID or Web App URL, strict HTML escaping
        assertEquals("", DriveLinkerScript.DEFAULT_WEB_APP_URL)
        assertTrue(script.contains("var ROOT_WA_FOLDER_ID = '';"))
        val xssMsg = CapturedMessage(
            id = "xss_1",
            groupName = "<script>alert(1)</script>",
            senderName = "<img src=x onerror=alert(2)>",
            messageText = "Hello <script>evil()</script>",
            timestamp = 1_702_000_000_000L,
            sourcePackage = "com.whatsapp"
        )
        val groupHtml = HtmlGenerator.generateGroupMessagesHtml(
            groupName = xssMsg.groupName,
            messages = listOf(xssMsg),
            zoneId = ZoneOffset.UTC
        )
        assertFalse(groupHtml.contains("<script>evil()</script>"))
        assertFalse(groupHtml.contains("<img src=x onerror=alert(2)>"))
        assertTrue(groupHtml.contains("&lt;script&gt;evil()&lt;/script&gt;"))

        // Security: GitHub token masking for Settings UI and redaction in logs (including /exec URLs)
        assertEquals("", com.veltz_org.wadrivesync.ui.screens.maskGithubTokenForUi(""))
        assertEquals("••••••••", com.veltz_org.wadrivesync.ui.screens.maskGithubTokenForUi("short"))
        assertEquals("ghp_••••wxyz", com.veltz_org.wadrivesync.ui.screens.maskGithubTokenForUi("ghp_1234567890wxyz"))
        val redactedTokenLog = com.veltz_org.wadrivesync.service.NotificationParser.redactSensitiveForLog(
            "Auth header failed with ghp_abcdef1234567890 and Bearer mysecrettokenvalue123 at https://script.google.com/macros/s/AKfycbTestSecretDeployment12345/exec?action=ping"
        )
        assertFalse(redactedTokenLog.contains("ghp_abcdef1234567890"))
        assertFalse(redactedTokenLog.contains("mysecrettokenvalue123"))
        assertFalse(redactedTokenLog.contains("AKfycbTestSecretDeployment12345"))
        assertTrue(redactedTokenLog.contains("[redacted-token]"))
        assertTrue(redactedTokenLog.contains("[redacted-webapp-url]"))
    }

    @Test
    fun gasLinkerScriptFixesAllSixProductionBugsAndPreservesHtmlMimeType() {
        val script = DriveLinkerScript.SCRIPT_CONTENT
        // Bug #1 & #2: no calls to nonexistent resolveGroupEntry_ or resolveRootFolder_
        assertFalse("resolveGroupEntry_ must not exist", script.contains("resolveGroupEntry_("))
        assertFalse("resolveRootFolder_ must not exist", script.contains("resolveRootFolder_("))
        assertTrue(script.contains("var rebuiltEntry = lookupGroupMapEntry_(rebuiltMap, requestedGroup);"))
        assertTrue(script.contains("var rootFolder = findWADriveSyncRootFolder_(false);"))

        // Bug #3: duplicate sibling group folders preserve newest messages.html without overwriting with empty
        assertTrue(script.contains("var bestKidModByGroup = {};"))
        assertTrue(script.contains("fastData.groups[gKeyFast].folderId = fId;"))
        assertTrue(script.contains("groupMap.groups[gKey].folderId = parentMeta.id;"))

        // Bug #4: server-side + client-side Drive inline <img> hydration with thumbnail fallback
        assertTrue(script.contains("function hydrateLinkedAnchorImgSrcs_(html)"))
        assertTrue(script.contains("rawHtml = hydrateLinkedAnchorImgSrcs_(rawHtml);"))
        assertTrue(script.contains("function hydrateDriveInlineImages()"))
        assertTrue(script.contains("https://drive.google.com/thumbnail?id="))

        // Bug #5: root folder auto-detection verifies WADriveSync marker and selects newest modified index.html
        assertTrue(script.contains("function isWADriveSyncIndexFile_(file)"))
        assertTrue(script.contains("function considerRootCandidate_(folder, idxFile, preferNamedBonus)"))

        // Bug #6: Drive.Files.update preserves text/html MIME type instead of resetting to text/plain
        assertTrue(script.contains("Utilities.newBlob(rewritten, 'text/html', htmlFile.getName())"))
        assertTrue(script.contains("Drive.Files.update({ mimeType: 'text/html' }, htmlFile.getId(), htmlBlob)"))
        // Option A zero-touch Drive runtime auto-update: compatible v1.0.140 bootloader verifies cleanly with ZERO phone update nag
        val compat140Json = """{"ok":true,"scriptVersion":"1.0.140","protocolVersion":2,"rootFound":true,"rootName":"WADriveSync","indexFound":true,"groupCount":12,"fastApi":true,"triggerInstalled":true}"""
        val compat140Res = DriveLinkerScript.parsePingResponse(
            "https://script.google.com/macros/s/AKfycbTest123/exec",
            200,
            compat140Json
        )
        assertEquals(DriveLinkerScript.ScriptVerificationStatus.VERIFIED, compat140Res.status)
        assertFalse(compat140Res.updateAvailable)
        assertTrue(compat140Res.message.contains("Auto-updating via Drive runtime"))
        val runtimeJson = DriveLinkerScript.buildGasRuntimeJson()
        assertTrue(runtimeJson.length < 65_000)
        assertTrue(runtimeJson.contains(""""autoUpdateMode":"drive_runtime""""))
        assertTrue(runtimeJson.contains("__waRefreshTodayCounts"))
        assertTrue(runtimeJson.contains("""data-incognito=\"true\""""))
        assertTrue(runtimeJson.contains("border:none !important"))
        assertTrue(runtimeJson.contains("outline:none !important"))
        assertTrue(runtimeJson.contains("background-color:var(--bg) !important"))
        assertTrue(runtimeJson.contains("background:var(--card) !important"))
        assertTrue(runtimeJson.contains("background:var(--self-card) !important"))
        assertTrue(runtimeJson.contains("@media (min-width:820px)"))
        assertTrue(runtimeJson.contains("@media (min-width:960px)"))
        assertTrue(script.contains("wa_gas_runtime_v2"))
        assertFalse(runtimeJson.contains("#0b0e14"))
        assertFalse(runtimeJson.contains("#202c33"))
        assertTrue(runtimeJson.contains("#wa-theme-btn"))
        assertTrue(runtimeJson.contains("#wa-spa-loading-pill{display:none !important"))
        assertTrue(runtimeJson.contains("getElementById('wa-theme-btn');if(tb)tb.remove()"))
        assertFalse(script.contains("__tb.id = 'wa-theme-btn'"))
        assertTrue(runtimeJson.contains("wa-idx-search"))
        assertTrue(runtimeJson.contains("wa-match-next"))
        assertTrue(runtimeJson.contains(".filter-search-input"))
        assertTrue(runtimeJson.contains("index-view"))
        val computerSetupText = DriveLinkerScript.buildComputerSetupShareText()
        assertTrue(computerSetupText.contains(DriveLinkerScript.APPS_SCRIPT_START_URL))
        assertTrue(computerSetupText.contains("never need to open Google Apps Script on your phone"))
        assertTrue(computerSetupText.contains("WADriveSync_Linker.gs"))
        // Past-date divider retroactive guard: rows above BOTH TODAY and PAST dividers are strictly past
        assertTrue(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.doesDividerImplyPrecedingRowsArePast(
                com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.PAST
            )
        )
        assertTrue(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.doesDividerImplyPrecedingRowsArePast(
                com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.TODAY
            )
        )
        assertFalse(
            com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.doesDividerImplyPrecedingRowsArePast(
                com.veltz_org.wadrivesync.service.WhatsAppAccessibilityService.Companion.DividerKind.NONE
            )
        )
        // Automatic-detect / manual-apply Apps Script update evaluator & .../copy shortcut
        val notConnected = DriveLinkerScript.evaluateAppsScriptUpdateStatus(
            webAppUrl = "",
            deployedVersion = null,
            verificationStatus = null,
            lastSyncedRuntimeVersion = null,
            acknowledgedSignature = null
        )
        assertFalse(notConnected.updateAvailable)
        assertEquals("Not connected", notConnected.statusLabel)

        val runtimeBehind = DriveLinkerScript.evaluateAppsScriptUpdateStatus(
            webAppUrl = "https://script.google.com/macros/s/AKfycbTest123/exec",
            deployedVersion = "1.0.143",
            verificationStatus = DriveLinkerScript.ScriptVerificationStatus.VERIFIED,
            lastSyncedRuntimeVersion = "1.0.156",
            acknowledgedSignature = null,
            currentAppVersion = "1.0.157",
            bundledScriptVersion = "1.0.143"
        )
        assertTrue(runtimeBehind.updateAvailable)
        assertEquals("Update available", runtimeBehind.statusLabel)

        val markedDone = DriveLinkerScript.evaluateAppsScriptUpdateStatus(
            webAppUrl = "https://script.google.com/macros/s/AKfycbTest123/exec",
            deployedVersion = "1.0.140",
            verificationStatus = DriveLinkerScript.ScriptVerificationStatus.VERIFIED,
            lastSyncedRuntimeVersion = "1.0.156",
            acknowledgedSignature = DriveLinkerScript.bundledRuntimeSignature("1.0.157", "1.0.143"),
            currentAppVersion = "1.0.157",
            bundledScriptVersion = "1.0.143"
        )
        assertFalse(markedDone.updateAvailable)
        assertEquals("Up to date", markedDone.statusLabel)

        assertEquals(
            "https://script.google.com/d/1AbCdEfGhIjKlMnOpQrStUvWx/copy",
            DriveLinkerScript.buildFreshCopyShortcutUrl("1AbCdEfGhIjKlMnOpQrStUvWx")
        )
        assertEquals(
            DriveLinkerScript.APPS_SCRIPT_START_URL,
            DriveLinkerScript.buildFreshCopyShortcutUrl(null)
        )
    }
}
