package com.veltz_org.wadrivesync.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.ui.FolderVerificationUiStatus
import com.veltz_org.wadrivesync.ui.ScriptVerificationUiStatus
import com.veltz_org.wadrivesync.ui.SetupWizardUiState
import com.veltz_org.wadrivesync.ui.components.AppBannerTone
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppFeedbackBanner
import com.veltz_org.wadrivesync.ui.components.AppIconBadge
import com.veltz_org.wadrivesync.ui.components.AppSectionCard
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import com.veltz_org.wadrivesync.ui.components.AppsScriptSetupSection
import com.veltz_org.wadrivesync.util.AppPermissionState
import com.veltz_org.wadrivesync.util.PermissionHelper
import com.veltz_org.wadrivesync.util.PermissionType
import kotlinx.coroutines.delay

internal enum class SetupWizardStep(val index: Int, val shortLabel: String) {
    DRIVE_FOLDER(0, "Folder"),
    WHATSAPP_WEB(1, "WhatsApp"),
    BATTERY(2, "Battery"),
    APPS_SCRIPT(3, "Script")
}

internal fun resolveInitialSetupWizardStep(
    hasFolder: Boolean,
    whatsAppWebLinked: Boolean,
    batteryGranted: Boolean,
    hasWebAppUrl: Boolean = false
): SetupWizardStep = when {
    !hasFolder -> SetupWizardStep.DRIVE_FOLDER
    !whatsAppWebLinked -> SetupWizardStep.WHATSAPP_WEB
    !batteryGranted -> SetupWizardStep.BATTERY
    !hasWebAppUrl -> SetupWizardStep.APPS_SCRIPT
    else -> SetupWizardStep.DRIVE_FOLDER
}

internal fun resolveNextIncompleteWizardStep(
    current: SetupWizardStep,
    hasFolder: Boolean,
    whatsAppWebLinked: Boolean,
    batteryGranted: Boolean,
    hasWebAppUrl: Boolean = false
): SetupWizardStep? {
    val ordered = when (current) {
        SetupWizardStep.DRIVE_FOLDER -> listOf(
            SetupWizardStep.WHATSAPP_WEB,
            SetupWizardStep.BATTERY,
            SetupWizardStep.APPS_SCRIPT
        )
        SetupWizardStep.WHATSAPP_WEB -> listOf(
            SetupWizardStep.BATTERY,
            SetupWizardStep.APPS_SCRIPT,
            SetupWizardStep.DRIVE_FOLDER
        )
        SetupWizardStep.BATTERY -> listOf(
            SetupWizardStep.APPS_SCRIPT,
            SetupWizardStep.DRIVE_FOLDER,
            SetupWizardStep.WHATSAPP_WEB
        )
        SetupWizardStep.APPS_SCRIPT -> listOf(
            SetupWizardStep.DRIVE_FOLDER,
            SetupWizardStep.WHATSAPP_WEB,
            SetupWizardStep.BATTERY
        )
    }
    return ordered.firstOrNull { step ->
        when (step) {
            SetupWizardStep.DRIVE_FOLDER -> !hasFolder
            SetupWizardStep.WHATSAPP_WEB -> !whatsAppWebLinked
            SetupWizardStep.BATTERY -> !batteryGranted
            SetupWizardStep.APPS_SCRIPT -> !hasWebAppUrl
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupWizardScreen(
    permissions: List<AppPermissionState>,
    selectedFolderName: String?,
    webAppUrl: String = "",
    wizardState: SetupWizardUiState,
    isWhatsAppWebLinked: Boolean = false,
    onOpenWhatsAppWeb: () -> Unit = {},
    onAllowClick: (AppPermissionState) -> Unit,
    onPickDriveFolderClick: () -> Unit,
    onSaveWebAppUrl: (String) -> Unit = {},
    onVerifyWebAppUrl: (String) -> Unit = {},
    onSkipSetup: () -> Unit,
    onFinishSetup: () -> Unit
) {
    val context = LocalContext.current
    val (stepDoneBg, stepDoneFg) = AppDesignTokens.successColors()
    val batteryPerm = permissions.firstOrNull { it.type == PermissionType.BATTERY_OPTIMIZATION }

    val hasFolder = !selectedFolderName.isNullOrBlank()
    val folderChecking = wizardState.folderVerification is FolderVerificationUiStatus.Checking
    val folderFailed = wizardState.folderVerification is FolderVerificationUiStatus.Failed
    val folderDone = hasFolder && !folderChecking && !folderFailed
    val whatsAppDone = isWhatsAppWebLinked
    val batteryDone = batteryPerm?.isGranted == true

    var webAppUrlInput by remember(webAppUrl) { mutableStateOf(webAppUrl) }

    val savedWebAppUrl = webAppUrl.trim()
    val trimmedUrlInput = webAppUrlInput.trim()
    val isValidWebAppUrlInput = trimmedUrlInput.isEmpty() ||
        ((trimmedUrlInput.startsWith("https://", ignoreCase = true) ||
            trimmedUrlInput.startsWith("http://", ignoreCase = true)) &&
            !trimmedUrlInput.contains(" "))
    val hasValidWebAppUrl = (trimmedUrlInput.isNotBlank() && isValidWebAppUrlInput) || savedWebAppUrl.isNotBlank()

    var currentStep by remember {
        mutableStateOf(
            resolveInitialSetupWizardStep(
                hasFolder = hasFolder,
                whatsAppWebLinked = whatsAppDone,
                batteryGranted = batteryDone,
                hasWebAppUrl = savedWebAppUrl.isNotBlank()
            )
        )
    }
    var awaitingFolderReturn by remember { mutableStateOf(false) }
    var prevWhatsAppDone by remember { mutableStateOf(whatsAppDone) }
    var prevBatteryDone by remember { mutableStateOf(batteryDone) }
    var autoFinishTriggered by remember { mutableStateOf(false) }

    // Auto-advance from Step 1 once the user picks a valid Google Drive folder
    LaunchedEffect(currentStep, awaitingFolderReturn, folderDone, folderChecking, folderFailed) {
        if (currentStep == SetupWizardStep.DRIVE_FOLDER && awaitingFolderReturn) {
            if (folderFailed) {
                awaitingFolderReturn = false
            } else if (folderDone) {
                delay(450L)
                awaitingFolderReturn = false
                val next = resolveNextIncompleteWizardStep(
                    current = SetupWizardStep.DRIVE_FOLDER,
                    hasFolder = true,
                    whatsAppWebLinked = whatsAppDone,
                    batteryGranted = batteryDone,
                    hasWebAppUrl = savedWebAppUrl.isNotBlank()
                )
                if (next != null) {
                    currentStep = next
                } else if (!autoFinishTriggered) {
                    autoFinishTriggered = true
                    onFinishSetup()
                }
            }
        }
    }

    // Auto-advance from Step 2 as soon as WhatsApp Web is linked
    LaunchedEffect(currentStep, whatsAppDone) {
        val newlyLinked = !prevWhatsAppDone && whatsAppDone
        prevWhatsAppDone = whatsAppDone
        if (currentStep == SetupWizardStep.WHATSAPP_WEB && newlyLinked) {
            delay(450L)
            val next = resolveNextIncompleteWizardStep(
                current = SetupWizardStep.WHATSAPP_WEB,
                hasFolder = folderDone,
                whatsAppWebLinked = true,
                batteryGranted = batteryDone,
                hasWebAppUrl = savedWebAppUrl.isNotBlank()
            )
            if (next != null) {
                currentStep = next
            } else if (!autoFinishTriggered) {
                autoFinishTriggered = true
                onFinishSetup()
            }
        }
    }

    // Auto-advance from Step 3 to Step 4 (Google Apps Script) once Battery Optimization is allowed
    LaunchedEffect(currentStep, batteryDone) {
        val newlyGranted = !prevBatteryDone && batteryDone
        prevBatteryDone = batteryDone
        if (currentStep == SetupWizardStep.BATTERY && newlyGranted) {
            delay(450L)
            val next = resolveNextIncompleteWizardStep(
                current = SetupWizardStep.BATTERY,
                hasFolder = folderDone,
                whatsAppWebLinked = whatsAppDone,
                batteryGranted = true,
                hasWebAppUrl = savedWebAppUrl.isNotBlank()
            )
            if (next != null) {
                currentStep = next
            } else if (!autoFinishTriggered) {
                autoFinishTriggered = true
                onFinishSetup()
            }
        }
    }

    val completedStepsCount = listOf(
        folderDone,
        whatsAppDone,
        batteryDone,
        savedWebAppUrl.isNotBlank()
    ).count { it }

    val animatedProgress by animateFloatAsState(
        targetValue = ((completedStepsCount.coerceAtLeast(currentStep.index)) + 1)
            .coerceAtMost(SetupWizardStep.entries.size)
            .toFloat() / SetupWizardStep.entries.size.toFloat(),
        animationSpec = tween(260),
        label = "setup_wizard_progress"
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = "Quick Setup",
                subtitle = "Step ${currentStep.index + 1} of ${SetupWizardStep.entries.size} · $completedStepsCount ready",
                actions = {
                    TextButton(onClick = onSkipSetup) {
                        Text("Skip")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Borderless Material 3 Expressive progress track & tonal step pills
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    trackColor = AppDesignTokens.innerCardContainerColor(),
                    strokeCap = StrokeCap.Round
                )
                // Horizontal scroll guarantees step pills never clip at 150-200% font scale
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SetupWizardStep.entries.forEach { step ->
                        val isDone = when (step) {
                            SetupWizardStep.DRIVE_FOLDER -> folderDone
                            SetupWizardStep.WHATSAPP_WEB -> whatsAppDone
                            SetupWizardStep.BATTERY -> batteryDone
                            SetupWizardStep.APPS_SCRIPT -> savedWebAppUrl.isNotBlank()
                        }
                        val isCurrent = step == currentStep
                        val pillBg by animateColorAsState(
                            targetValue = when {
                                isCurrent -> MaterialTheme.colorScheme.primary
                                isDone -> stepDoneBg
                                else -> AppDesignTokens.cardContainerColor()
                            },
                            animationSpec = tween(200),
                            label = "wizardStepPillBg"
                        )
                        val pillFg by animateColorAsState(
                            targetValue = when {
                                isCurrent -> MaterialTheme.colorScheme.onPrimary
                                isDone -> stepDoneFg
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            animationSpec = tween(200),
                            label = "wizardStepPillFg"
                        )
                        Surface(
                            color = pillBg,
                            shape = AppDesignTokens.PillShape,
                            border = AppDesignTokens.optionalCardBorder(),
                            onClick = { currentStep = step }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (isDone) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = pillFg,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                                Text(
                                    text = "${step.index + 1}. ${step.shortLabel}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isCurrent || isDone) FontWeight.Bold else FontWeight.Medium,
                                    color = pillFg,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            // Focused compact step card
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    val forward = targetState.index >= initialState.index
                    val enter = slideInHorizontally(tween(210)) { fullWidth ->
                        if (forward) fullWidth / 5 else -fullWidth / 5
                    } + fadeIn(tween(190))
                    val exit = slideOutHorizontally(tween(160)) { fullWidth ->
                        if (forward) -fullWidth / 5 else fullWidth / 5
                    } + fadeOut(tween(140))
                    enter togetherWith exit
                },
                label = "SetupWizardStepTransition"
            ) { visibleStep ->
            when (visibleStep) {
                SetupWizardStep.DRIVE_FOLDER -> {
                    val errorMsg = (wizardState.folderVerification as? FolderVerificationUiStatus.Failed)?.message
                    WizardActionStepCard(
                        icon = Icons.Default.FolderOpen,
                        title = "Choose a Backup Folder",
                        subtitle = "Pick a Google Drive folder using Android's native picker (no OAuth or Google Sign-In). Tracked chats archive to HTML and sync when charging for minimal battery use.",
                        isDone = folderDone,
                        doneLabel = selectedFolderName?.let { "Ready: $it" } ?: "Folder ready",
                        isBusy = folderChecking,
                        busyLabel = "Checking folder...",
                        errorMessage = errorMsg,
                        primaryButtonText = when {
                            folderDone -> "Continue"
                            folderFailed -> "Choose Another Folder"
                            else -> "Choose Drive Folder"
                        },
                        onPrimaryClick = {
                            if (folderDone) {
                                currentStep = SetupWizardStep.WHATSAPP_WEB
                            } else {
                                awaitingFolderReturn = true
                                onPickDriveFolderClick()
                            }
                        },
                        secondaryButtonText = if (folderDone) "Change Folder" else null,
                        onSecondaryClick = if (folderDone) {
                            {
                                awaitingFolderReturn = true
                                onPickDriveFolderClick()
                            }
                        } else {
                            null
                        }
                    )
                }

                SetupWizardStep.WHATSAPP_WEB -> {
                    WizardActionStepCard(
                        icon = Icons.Default.Language,
                        title = "Link WhatsApp Web",
                        subtitle = "Sign in to WhatsApp Web inside this app (tap 'Log in with phone number' if using this same phone). No Notification Access or Accessibility restricted settings required.",
                        isDone = whatsAppDone,
                        doneLabel = "WhatsApp Web connected",
                        primaryButtonText = if (whatsAppDone) "Continue" else "Link WhatsApp Web",
                        onPrimaryClick = {
                            if (whatsAppDone) {
                                currentStep = SetupWizardStep.BATTERY
                            } else {
                                onOpenWhatsAppWeb()
                            }
                        },
                        secondaryButtonText = if (!whatsAppDone) "Next: Battery Settings" else "Open WhatsApp Web",
                        onSecondaryClick = {
                            if (!whatsAppDone) {
                                currentStep = SetupWizardStep.BATTERY
                            } else {
                                onOpenWhatsAppWeb()
                            }
                        }
                    )
                }

                SetupWizardStep.BATTERY -> {
                    WizardActionStepCard(
                        icon = Icons.Default.BatteryChargingFull,
                        title = "Low-Battery Background Capture",
                        subtitle = "Default When Charging mode logs messages in ~2ms with zero polling and defers Drive uploads until plugged in. Unrestricted background keeps the passive listener alive.",
                        isDone = batteryDone,
                        doneLabel = "Background capture protected",
                        primaryButtonText = if (batteryDone) "Continue" else "Allow Background Capture",
                        onPrimaryClick = {
                            if (batteryDone) {
                                currentStep = SetupWizardStep.APPS_SCRIPT
                            } else if (batteryPerm != null) {
                                onAllowClick(batteryPerm)
                            }
                        },
                        secondaryButtonText = if (!batteryDone) "Next: Google Apps Script" else null,
                        onSecondaryClick = if (!batteryDone) {
                            { currentStep = SetupWizardStep.APPS_SCRIPT }
                        } else {
                            null
                        }
                    )
                }

                SetupWizardStep.APPS_SCRIPT -> {
                    val isScriptVerified = (wizardState.scriptVerification as? ScriptVerificationUiStatus.Completed)?.result?.isSuccess == true
                    val isScriptConnected = isScriptVerified || savedWebAppUrl.isNotBlank()
                    AppSectionCard(
                        contentPadding = PaddingValues(20.dp),
                        verticalSpacing = 12.dp
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AppIconBadge(
                                    icon = if (isScriptConnected) Icons.Default.CheckCircle else Icons.Default.Code,
                                    containerColor = if (isScriptConnected) stepDoneBg else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    contentColor = if (isScriptConnected) stepDoneFg else MaterialTheme.colorScheme.primary,
                                    size = 44.dp
                                )
                                Text(
                                    text = "Google Apps Script (Optional)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            AppsScriptSetupSection(
                                wizardState = wizardState,
                                webAppUrl = webAppUrl,
                                webAppUrlInput = webAppUrlInput,
                                onWebAppUrlInputChange = { webAppUrlInput = it },
                                onSaveWebAppUrl = onSaveWebAppUrl,
                                onVerifyWebAppUrl = onVerifyWebAppUrl,
                                showViewerLinkActions = false
                            )

                            Button(
                                onClick = {
                                    if (trimmedUrlInput.isNotBlank() && isValidWebAppUrlInput && trimmedUrlInput != savedWebAppUrl) {
                                        onSaveWebAppUrl(trimmedUrlInput)
                                    }
                                    autoFinishTriggered = true
                                    onFinishSetup()
                                },
                                enabled = isValidWebAppUrlInput,
                                shape = AppDesignTokens.ButtonShape,
                                contentPadding = AppDesignTokens.ButtonContentPadding,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 50.dp)
                            ) {
                                Text(
                                    when {
                                        trimmedUrlInput.isNotBlank() && trimmedUrlInput != savedWebAppUrl -> "Save URL & Finish Setup"
                                        hasValidWebAppUrl -> "Open WADriveSync"
                                        else -> "Finish Setup (Skip Script)"
                                    }
                                )
                            }
                        }
                    }
                }
            }
            }

            if (currentStep.index > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    FilledTonalButton(
                        onClick = {
                            currentStep = SetupWizardStep.entries[currentStep.index - 1]
                        },
                        shape = AppDesignTokens.ButtonShape,
                        contentPadding = AppDesignTokens.ButtonContentPadding,
                        modifier = Modifier.defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Back")
                    }
                }
            }

            Text(
                text = "All options can be updated anytime in Settings.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun WizardHeroIconBadge(
    icon: ImageVector,
    isDone: Boolean
) {
    val (stepDoneBg, stepDoneFg) = AppDesignTokens.successColors()
    val containerColor = if (isDone) stepDoneBg else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val contentColor = if (isDone) stepDoneFg else MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(58.dp)
            .clip(CircleShape)
            .background(containerColor)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(28.dp)
        )
    }
}

@Composable
private fun WizardActionStepCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isDone: Boolean,
    doneLabel: String,
    isBusy: Boolean = false,
    busyLabel: String = "",
    errorMessage: String? = null,
    primaryButtonText: String,
    onPrimaryClick: () -> Unit,
    secondaryButtonText: String? = null,
    onSecondaryClick: (() -> Unit)? = null
) {
    AppSectionCard(
        contentPadding = PaddingValues(20.dp),
        verticalSpacing = 12.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WizardHeroIconBadge(
                icon = if (isDone) Icons.Default.CheckCircle else icon,
                isDone = isDone
            )

            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            when {
                isBusy -> {
                    Surface(
                        color = AppDesignTokens.innerCardContainerColor(),
                        shape = AppDesignTokens.InnerCardShape,
                        border = AppDesignTokens.optionalCardBorder(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = busyLabel, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                !errorMessage.isNullOrBlank() -> {
                    AppFeedbackBanner(
                        message = errorMessage,
                        tone = AppBannerTone.ERROR
                    )
                }
                isDone -> {
                    AppFeedbackBanner(
                        message = doneLabel,
                        tone = AppBannerTone.SUCCESS
                    )
                }
            }

            Button(
                onClick = onPrimaryClick,
                enabled = !isBusy,
                shape = AppDesignTokens.ButtonShape,
                contentPadding = AppDesignTokens.ButtonContentPadding,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 50.dp)
            ) {
                Text(primaryButtonText)
            }

            if (!secondaryButtonText.isNullOrBlank() && onSecondaryClick != null) {
                TextButton(
                    onClick = onSecondaryClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(secondaryButtonText)
                }
            }
        }
    }
}

@Composable
private fun WizardPermissionChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isGranted: Boolean,
    onAllowClick: () -> Unit
) {
    val (stepDoneBg, stepDoneFg) = AppDesignTokens.successColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (isGranted) stepDoneBg.copy(alpha = 0.55f)
                else AppDesignTokens.innerCardContainerColor()
            )
            .clickable(enabled = !isGranted, onClick = onAllowClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = if (isGranted) Icons.Default.CheckCircle else icon,
            contentDescription = null,
            tint = if (isGranted) stepDoneFg else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (isGranted) stepDoneFg else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (isGranted) stepDoneBg
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (isGranted) "Done" else "Allow",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                color = if (isGranted) stepDoneFg else MaterialTheme.colorScheme.primary
            )
        }
    }
}
