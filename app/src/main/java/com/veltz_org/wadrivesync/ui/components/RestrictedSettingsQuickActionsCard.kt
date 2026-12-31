package com.veltz_org.wadrivesync.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.util.PermissionHelper

/**
 * Concise Android 13+ Restricted Settings explanation and 1-tap App Info shortcut
 * for sideloaded APKs, shared by SetupWizard and Permissions & Battery Settings.
 */
@Composable
fun RestrictedSettingsQuickActionsCard(
    onOpenAppInfo: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val launchAppInfo = onOpenAppInfo ?: {
        runCatching {
            context.startActivity(PermissionHelper.buildAppDetailsSettingsIntent(context))
        }
        Unit
    }

    AppSectionCard(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f),
        borderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.28f),
        verticalSpacing = 10.dp
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppIconBadge(
                icon = Icons.Default.Info,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = "Android 13+ Restricted Settings & Battery",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = "On Android 13+, APKs installed outside Google Play lock Notification Access and Accessibility behind \"Restricted settings\". To unlock them: tap Open App Info below -> tap the top-right 3 dots -> tap \"Allow restricted settings\", then enable the permissions below.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FilledTonalButton(
            onClick = launchAppInfo,
            shape = AppDesignTokens.ButtonShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AppDesignTokens.MinButtonHeight)
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Open App Info",
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}
