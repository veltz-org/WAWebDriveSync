package com.veltz_org.wadrivesync.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.ui.ScriptVerificationUiStatus
import com.veltz_org.wadrivesync.ui.SetupWizardUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class AppsScriptSetupTab(val index: Int, val label: String) {
    SAF_DRIVE_FOLDER(0, "1. Drive"),
    INSTALL_AUTO_UPDATE(1, "2. Script"),
    CONNECT_VERIFY(2, "3. Verify"),
    TRIGGERS_VIEWER(3, "4. Viewer")
}

internal fun resolveInitialAppsScriptSetupTab(): AppsScriptSetupTab =
    AppsScriptSetupTab.SAF_DRIVE_FOLDER

/**
 * Streamlined, zero-OAuth Google Apps Script & Web Viewer control center shared by BOTH
 * Setup Wizard and Settings. Uses [DriveLinkerScript.computeCanonicalSha256] safely and
 * groups Web App verification, viewer links, script updates, and remote triggers cleanly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppsScriptSetupSection(
    wizardState: SetupWizardUiState,
    webAppUrl: String,
    webAppUrlInput: String,
    onWebAppUrlInputChange: (String) -> Unit,
    onSaveWebAppUrl: (String) -> Unit,
    onVerifyWebAppUrl: (String) -> Unit,
    showViewerLinkActions: Boolean = false
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val savedUrl = webAppUrl.trim()
    val trimmedInput = webAppUrlInput.trim()

    var scriptCopied by remember { mutableStateOf(false) }
    var webAppLinkCopied by remember { mutableStateOf(false) }
    var webAppUrlSaved by remember { mutableStateOf(false) }
    var isRunningRemoteControl by remember { mutableStateOf(false) }
    var remoteControlMessage by remember { mutableStateOf<String?>(null) }
    var autoConfiguredForUrl by remember { mutableStateOf("") }
    val lifecycleOwner = LocalLifecycleOwner.current
    val verificationResult = (wizardState.scriptVerification as? ScriptVerificationUiStatus.Completed)?.result
    val requiresScriptUpdate = verificationResult != null &&
        verificationResult.status == DriveLinkerScript.ScriptVerificationStatus.OUTDATED
    var showAdvancedControls by remember(savedUrl, verificationResult?.status) {
        mutableStateOf(
            savedUrl.isBlank() || requiresScriptUpdate
        )
    }

    val scriptHashShort = remember(context) {
        DriveLinkerScript.computeCanonicalSha256(context).take(8)
    }

    // Auto-detect a copied /exec URL from clipboard when returning from script.google.com
    DisposableEffect(lifecycleOwner, savedUrl, trimmedInput) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && savedUrl.isBlank() && trimmedInput.isBlank()) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                if (clip.isNotBlank() && DriveLinkerScript.validateWebAppUrlFormat(clip) == null) {
                    onWebAppUrlInputChange(clip)
                    onSaveWebAppUrl(clip)
                    onVerifyWebAppUrl(clip)
                    Toast.makeText(context, "Detected Apps Script URL & started auto-setup", Toast.LENGTH_SHORT).show()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(savedUrl) {
        if (savedUrl.isNotBlank() &&
            DriveLinkerScript.validateWebAppUrlFormat(savedUrl) == null &&
            wizardState.scriptVerification is ScriptVerificationUiStatus.Idle
        ) {
            onVerifyWebAppUrl(savedUrl)
        }
    }

    // Automatically install the 1-minute trigger & run link sync once a deployment verifies
    LaunchedEffect(savedUrl, verificationResult?.status, verificationResult?.triggerInstalled) {
        if (savedUrl.isNotBlank() &&
            verificationResult != null &&
            verificationResult.isSuccess &&
            autoConfiguredForUrl != savedUrl
        ) {
            autoConfiguredForUrl = savedUrl
            isRunningRemoteControl = true
            val autoRes = DriveLinkerScript.ensureSetupAndRunSync(savedUrl)
            remoteControlMessage = autoRes.message
            isRunningRemoteControl = false
        }
    }

    LaunchedEffect(scriptCopied) {
        if (scriptCopied) {
            delay(2_500L)
            scriptCopied = false
        }
    }
    LaunchedEffect(webAppLinkCopied) {
        if (webAppLinkCopied) {
            delay(2_500L)
            webAppLinkCopied = false
        }
    }
    LaunchedEffect(webAppUrlSaved) {
        if (webAppUrlSaved) {
            delay(2_500L)
            webAppUrlSaved = false
        }
    }

    val urlFormatError = if (trimmedInput.isEmpty()) null else DriveLinkerScript.validateWebAppUrlFormat(trimmedInput)
    val isValidInputUrl = urlFormatError == null
    val isModified = trimmedInput != savedUrl
    val actionableUrl = trimmedInput.takeIf { it.isNotBlank() && isValidInputUrl }
        ?: savedUrl.takeIf { it.isNotBlank() }
        ?: ""
    val isVerifying = wizardState.scriptVerification is ScriptVerificationUiStatus.Checking
    val detectedEditorUrl = verificationResult?.editorUrl?.takeIf { it.isNotBlank() }
        ?: DriveLinkerScript.APPS_SCRIPT_START_URL
    val (okBg, okFg) = AppDesignTokens.successColors()
    val (warnBg, warnFg) = AppDesignTokens.warningColors()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Live Health & Capability Pills (shown when verified)
        if (verificationResult != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val verText = verificationResult.deployedVersion?.let { "Deployed v$it" } ?: "Script"
                AppStatusPill(
                    text = verText,
                    containerColor = if (verificationResult.isSuccess) okBg else warnBg,
                    contentColor = if (verificationResult.isSuccess) okFg else warnFg
                )
                if (verificationResult.isSuccess) {
                    AppStatusPill(
                        text = "Auto-Updates Saved in Drive",
                        containerColor = okBg,
                        contentColor = okFg
                    )
                }
                AppStatusPill(
                    text = if (verificationResult.fastApiEnabled) "Drive API v3" else "DriveApp Mode",
                    containerColor = if (verificationResult.fastApiEnabled) okBg else warnBg,
                    contentColor = if (verificationResult.fastApiEnabled) okFg else warnFg
                )
                AppStatusPill(
                    text = if (verificationResult.triggerInstalled) "1-Min Trigger On" else "No Trigger",
                    containerColor = if (verificationResult.triggerInstalled) okBg else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (verificationResult.triggerInstalled) okFg else MaterialTheme.colorScheme.onSecondaryContainer
                )
                if (!verificationResult.rootFolderName.isNullOrBlank()) {
                    AppStatusPill(
                        text = "${verificationResult.groupCount} Group(s)",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        // Card 1: Web App Connection & Viewer Actions
        AppInnerCard(
            contentPadding = PaddingValues(12.dp),
            verticalSpacing = 8.dp
        ) {
            Text(
                text = "Web App Connection",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextField(
                    value = webAppUrlInput,
                    onValueChange = onWebAppUrlInputChange,
                    label = { Text("Web App URL (/exec)") },
                    placeholder = { Text("https://script.google.com/macros/s/.../exec") },
                    singleLine = true,
                    shape = AppDesignTokens.InnerCardShape,
                    colors = AppDesignTokens.flatTextFieldColors(),
                    isError = !isValidInputUrl,
                    supportingText = if (urlFormatError != null) {
                        { Text(urlFormatError) }
                    } else {
                        null
                    },
                    trailingIcon = {
                        if (webAppUrlInput.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    onWebAppUrlInputChange("")
                                    if (savedUrl.isNotEmpty()) {
                                        onSaveWebAppUrl("")
                                        webAppUrlSaved = true
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear URL",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        onWebAppUrlInputChange(trimmedInput)
                        onSaveWebAppUrl(trimmedInput)
                        webAppUrlSaved = true
                        Toast.makeText(context, "Web App URL saved", Toast.LENGTH_SHORT).show()
                    },
                    enabled = isModified && isValidInputUrl,
                    shape = AppDesignTokens.ButtonShape,
                    contentPadding = AppDesignTokens.ButtonContentPadding,
                    modifier = Modifier.defaultMinSize(minWidth = 72.dp, minHeight = AppDesignTokens.MinButtonHeight)
                ) {
                    Text(
                        text = if (!isModified && savedUrl.isNotBlank()) "Saved" else "Save",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = {
                    val target = trimmedInput.ifBlank { savedUrl }
                    if (target.isNotBlank() && isValidInputUrl && trimmedInput != savedUrl) {
                        onSaveWebAppUrl(trimmedInput)
                    }
                    onVerifyWebAppUrl(target)
                },
                enabled = !isVerifying && (trimmedInput.isNotBlank() || savedUrl.isNotBlank()),
                shape = AppDesignTokens.ButtonShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Verifying...", maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Verify & Check v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (actionableUrl.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (isModified && isValidInputUrl && trimmedInput.isNotBlank()) {
                                onSaveWebAppUrl(trimmedInput)
                            }
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("WADriveSync Web Viewer", actionableUrl)
                            )
                            webAppLinkCopied = true
                            Toast.makeText(context, "Viewer link copied", Toast.LENGTH_SHORT).show()
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = if (webAppLinkCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (webAppLinkCopied) "Copied" else "Copy Link", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(actionableUrl)))
                            }.onFailure {
                                Toast.makeText(context, "Could not open Web Viewer", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Open Viewer", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "WADriveSync Archive Viewer")
                                putExtra(Intent.EXTRA_TEXT, actionableUrl)
                            }
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(shareIntent, "Share Web Viewer Link")
                                )
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share Web Viewer Link"
                        )
                    }
                }
            } else if (showViewerLinkActions) {
                Text(
                    text = "Paste and save your deployed /exec URL above to enable the Web Viewer and remote sync.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (webAppUrlSaved && verificationResult == null && !isVerifying) {
                AppFeedbackBanner(
                    message = "Web App URL saved. Tap Verify to confirm connection and script version.",
                    tone = AppBannerTone.INFO
                )
            }
        }

        if (verificationResult != null) {
            val isOk = verificationResult.isSuccess
            val isWarn = verificationResult.status == DriveLinkerScript.ScriptVerificationStatus.OUTDATED ||
                verificationResult.status == DriveLinkerScript.ScriptVerificationStatus.MISSING_FOLDER
            AppFeedbackBanner(
                message = verificationResult.message,
                tone = when {
                    isOk -> AppBannerTone.SUCCESS
                    isWarn -> AppBannerTone.WARNING
                    else -> AppBannerTone.ERROR
                }
            )
        }

        if (requiresScriptUpdate) {
            AppInnerCard(
                contentPadding = PaddingValues(12.dp),
                verticalSpacing = 6.dp
            ) {
                Text(
                    text = "Automatic Web Viewer Updates Active",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Your Web Viewer updates automatically via Google Drive on every sync — no manual copy or redeploy needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Card 2: Script Code & Remote Controls (collapsible when already connected and up to date)
        AppInnerCard(
            contentPadding = PaddingValues(12.dp),
            verticalSpacing = 8.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvancedControls = !showAdvancedControls },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Script & Remote Controls",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (verificationResult?.isSuccess == true) {
                            "Auto-updating via Drive runtime · No Apps Script needed on phone"
                        } else {
                            "Bootloader v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}" +
                                (if (scriptHashShort.isNotBlank()) " ($scriptHashShort)" else "") +
                                " · One-time setup, auto-updates via Drive"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (showAdvancedControls) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (showAdvancedControls) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = showAdvancedControls) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider()

                    FilledTonalButton(
                        onClick = {
                            val shareText = DriveLinkerScript.buildComputerSetupShareText(context)
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "WADriveSync One-Time Computer Setup")
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(shareIntent, "Send Setup to Computer")
                                )
                            }.onFailure {
                                Toast.makeText(context, "Could not open share sheet", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Send One-Time Setup to Computer", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                        onClick = {
                            val canonicalScript = runCatching {
                                DriveLinkerScript.loadCanonicalScript(context)
                            }.getOrDefault("")
                            if (canonicalScript.isNotBlank()) {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText(DriveLinkerScript.FILE_NAME, canonicalScript)
                                )
                                scriptCopied = true
                                Toast.makeText(
                                    context,
                                    "Copied script v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION} — paste into Code.gs at script.google.com",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = if (scriptCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (scriptCopied) {
                                "Copied v${DriveLinkerScript.CANONICAL_SCRIPT_VERSION}"
                            } else {
                                "Copy Script to Clipboard"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(detectedEditorUrl))
                                )
                            }.onFailure {
                                Toast.makeText(context, "Could not open Apps Script editor", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open Apps Script Editor", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                if (isRunningRemoteControl || actionableUrl.isBlank()) return@FilledTonalButton
                                isRunningRemoteControl = true
                                remoteControlMessage = null
                                coroutineScope.launch {
                                    val res = DriveLinkerScript.triggerRemoteAction(actionableUrl, "install_trigger")
                                    remoteControlMessage = res.message
                                    isRunningRemoteControl = false
                                }
                            },
                            enabled = !isRunningRemoteControl && actionableUrl.isNotBlank(),
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Build,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Install Trigger", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = {
                                if (isRunningRemoteControl || actionableUrl.isBlank()) return@FilledTonalButton
                                isRunningRemoteControl = true
                                remoteControlMessage = null
                                coroutineScope.launch {
                                    val res = DriveLinkerScript.triggerRemoteAction(actionableUrl, "run_sync")
                                    remoteControlMessage = res.message
                                    isRunningRemoteControl = false
                                }
                            },
                            enabled = !isRunningRemoteControl && actionableUrl.isNotBlank(),
                            shape = AppDesignTokens.ButtonShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Run Linker Sync", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Text(
                        text = "Script code stays in the app and is never written to Google Drive.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (!remoteControlMessage.isNullOrBlank()) {
                        AppFeedbackBanner(
                            message = remoteControlMessage.orEmpty(),
                            tone = AppBannerTone.INFO
                        )
                    }
                }
            }
        }
    }
}
