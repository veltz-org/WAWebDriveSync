package com.veltz_org.wadrivesync.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.data.html.SenderColorPalette
import com.veltz_org.wadrivesync.data.media.MediaSyncHelper
import com.veltz_org.wadrivesync.data.model.CapturedMessage
import com.veltz_org.wadrivesync.data.model.MediaCategory
import com.veltz_org.wadrivesync.data.model.PollData
import com.veltz_org.wadrivesync.data.model.PollParser
import com.veltz_org.wadrivesync.data.model.ReactionFormatter
import com.veltz_org.wadrivesync.data.model.TrackedGroupSummary
import com.veltz_org.wadrivesync.service.NotificationParser
import com.veltz_org.wadrivesync.ui.components.AppConfirmDialog
import com.veltz_org.wadrivesync.ui.components.AppDesignTokens
import com.veltz_org.wadrivesync.ui.components.AppModalBottomSheet
import com.veltz_org.wadrivesync.ui.components.AppStatusPill
import com.veltz_org.wadrivesync.ui.components.AppTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class
)
@Composable
fun GroupHistoryScreen(
    whatsappTitle: String,
    displayName: String,
    groupFolderName: String = HtmlGenerator.sanitizeFolderName(whatsappTitle),
    isIncognito: Boolean = false,
    messages: List<CapturedMessage>,
    trackedGroups: List<TrackedGroupSummary> = emptyList(),
    onDeleteMessage: (messageId: String) -> Unit,
    onDeleteMessages: (messageIds: Set<String>) -> Unit = { ids -> ids.forEach(onDeleteMessage) },
    onMoveMessagesToGroup: (targetGroupWhatsappTitle: String, messageIds: Set<String>) -> Unit = { _, _ -> },
    onOpenHtml: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isDarkTheme = AppDesignTokens.isDarkTheme()
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedMessageIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeleteMessages by remember { mutableStateOf<List<CapturedMessage>>(emptyList()) }
    var pendingMoveMessageIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var moveTargetQuery by remember { mutableStateOf("") }

    val orderedMessages = remember(messages) {
        messages
            .filterNot { HtmlGenerator.shouldExcludeMessage(it) }
            .sortedByDescending { it.timestamp }
    }

    val currentNormKey = remember(whatsappTitle) {
        NotificationParser.normalizeGroupKey(whatsappTitle)
    }
    val moveTargetGroups = remember(trackedGroups, whatsappTitle, currentNormKey) {
        trackedGroups.filter { group ->
            !group.whatsappTitle.equals(whatsappTitle, ignoreCase = true) &&
                NotificationParser.normalizeGroupKey(group.whatsappTitle) != currentNormKey
        }
    }

    LaunchedEffect(orderedMessages) {
        val validIds = orderedMessages.mapTo(HashSet()) { it.id }
        val filtered = selectedMessageIds.filterTo(LinkedHashSet()) { it in validIds }
        if (filtered.size != selectedMessageIds.size) {
            selectedMessageIds = filtered
            if (filtered.isEmpty()) isSelectionMode = false
        }
    }

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedMessageIds = emptySet()
    }

    fun toggleMessageSelection(msgId: String) {
        val next = if (msgId in selectedMessageIds) {
            selectedMessageIds - msgId
        } else {
            selectedMessageIds + msgId
        }
        selectedMessageIds = next
        if (next.isEmpty()) {
            isSelectionMode = false
        }
    }

    if (pendingDeleteMessages.isNotEmpty()) {
        val deleteBatch = pendingDeleteMessages
        val isSingle = deleteBatch.size == 1
        val singleMsg = deleteBatch.firstOrNull()
        val preview = remember(singleMsg) {
            singleMsg?.let { HtmlGenerator.formatCardPreviewText(it).take(120) }.orEmpty()
        }
        AppConfirmDialog(
            onDismissRequest = { pendingDeleteMessages = emptyList() },
            title = if (isSingle) "Delete message permanently?" else "Delete ${deleteBatch.size} messages permanently?",
            icon = Icons.Default.DeleteOutline,
            iconContainerColor = MaterialTheme.colorScheme.errorContainer,
            iconContentColor = MaterialTheme.colorScheme.onErrorContainer,
            confirmButton = {
                Button(
                    onClick = {
                        val ids = deleteBatch.mapTo(LinkedHashSet()) { it.id }
                        if (ids.size == 1) {
                            onDeleteMessage(ids.first())
                        } else {
                            onDeleteMessages(ids)
                        }
                        selectedMessageIds = selectedMessageIds - ids
                        if (selectedMessageIds.isEmpty()) isSelectionMode = false
                        pendingDeleteMessages = emptyList()
                    },
                    shape = AppDesignTokens.ButtonShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(if (isSingle) "Delete" else "Delete (${deleteBatch.size})")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMessages = emptyList() }) {
                    Text("Cancel")
                }
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isSingle && singleMsg != null) {
                    Text(
                        text = "${singleMsg.senderName} • ${HtmlGenerator.formatTimestamp(singleMsg.timestamp)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
                    )
                } else {
                    Text(
                        text = "${deleteBatch.size} selected messages from \"$displayName\" will be permanently removed.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    text = "Permanently deletes from encrypted local storage and Google Drive. Deleted messages are tombstoned so they will not be re-imported.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (pendingMoveMessageIds.isNotEmpty()) {
        val moveIds = pendingMoveMessageIds
        val filteredTargets = remember(moveTargetGroups, moveTargetQuery) {
            val q = moveTargetQuery.trim()
            if (q.isEmpty()) moveTargetGroups
            else moveTargetGroups.filter {
                it.displayName.contains(q, ignoreCase = true) ||
                    it.whatsappTitle.contains(q, ignoreCase = true)
            }
        }
        val moveSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        AppModalBottomSheet(
            onDismissRequest = {
                pendingMoveMessageIds = emptySet()
                moveTargetQuery = ""
            },
            sheetState = moveSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = if (moveIds.size == 1) {
                            "Move message to another group"
                        } else {
                            "Move ${moveIds.size} messages to another group"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Removes from \"$displayName\" and inserts chronologically into the selected tracked group.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (moveTargetGroups.size >= 5) {
                    TextField(
                        value = moveTargetQuery,
                        onValueChange = { moveTargetQuery = it },
                        placeholder = { Text("Search tracked groups...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (moveTargetQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { moveTargetQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = AppDesignTokens.InnerCardShape,
                        colors = AppDesignTokens.flatTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (filteredTargets.isEmpty()) {
                    Surface(
                        shape = AppDesignTokens.InnerCardShape,
                        color = AppDesignTokens.innerCardContainerColor(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (moveTargetGroups.isEmpty()) {
                                "Add at least one other tracked group to move messages."
                            } else {
                                "No tracked groups match \"$moveTargetQuery\"."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = filteredTargets,
                            key = { it.whatsappTitle }
                        ) { target ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AppDesignTokens.InnerCardShape)
                                    .background(AppDesignTokens.innerCardContainerColor())
                                    .clickable {
                                        onMoveMessagesToGroup(target.whatsappTitle, moveIds)
                                        val count = moveIds.size
                                        Toast.makeText(
                                            context,
                                            "Moved $count ${if (count == 1) "message" else "messages"} to ${target.displayName}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        pendingMoveMessageIds = emptySet()
                                        moveTargetQuery = ""
                                        selectedMessageIds = selectedMessageIds - moveIds
                                        if (selectedMessageIds.isEmpty()) isSelectionMode = false
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                GroupAvatar(
                                    displayName = target.displayName,
                                    isDarkTheme = isDarkTheme,
                                    customAccentHex = target.customAccentHex,
                                    resolvedAvatarHex = target.resolvedAvatarHex,
                                    size = 38.dp
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = target.displayName,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            textDirection = TextDirection.Content
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sub = buildString {
                                        if (target.displayName != target.whatsappTitle) {
                                            append(target.whatsappTitle)
                                            append(" · ")
                                        }
                                        append("${target.messageCount} messages")
                                    }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                    contentDescription = "Move to ${target.displayName}",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                isSelectionMode = false
                                selectedMessageIds = emptySet()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel selection"
                            )
                        }
                    },
                    title = {
                        Text(
                            text = "${selectedMessageIds.size} selected",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                selectedMessageIds = if (selectedMessageIds.size == orderedMessages.size) {
                                    emptySet()
                                } else {
                                    orderedMessages.mapTo(LinkedHashSet()) { it.id }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.SelectAll,
                                contentDescription = "Select all messages"
                            )
                        }
                        if (moveTargetGroups.isNotEmpty()) {
                            IconButton(
                                enabled = selectedMessageIds.isNotEmpty(),
                                onClick = {
                                    moveTargetQuery = ""
                                    pendingMoveMessageIds = selectedMessageIds
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                    contentDescription = "Move selected messages"
                                )
                            }
                        }
                        IconButton(
                            enabled = selectedMessageIds.isNotEmpty(),
                            onClick = {
                                pendingDeleteMessages = orderedMessages.filter { it.id in selectedMessageIds }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Delete selected messages",
                                tint = if (selectedMessageIds.isNotEmpty()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.38f)
                                }
                            )
                        }
                    }
                )
            } else {
                AppTopBar(
                    title = displayName,
                    subtitle = if (isIncognito) {
                        "Incognito · ${orderedMessages.size} captured messages"
                    } else {
                        "${orderedMessages.size} captured messages"
                    },
                    onBack = onBack,
                    actions = {
                        if (isIncognito) {
                            AppStatusPill(
                                text = "Incognito",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        if (orderedMessages.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    isSelectionMode = true
                                    selectedMessageIds = emptySet()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Checklist,
                                    contentDescription = "Select multiple messages"
                                )
                            }
                        }
                        TextButton(onClick = onOpenHtml) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("HTML")
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        if (orderedMessages.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "No captured messages yet for \"$whatsappTitle\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "history_hint") {
                    Text(
                        text = if (isSelectionMode) {
                            "Tap messages to select • Use top bar to Move or Delete."
                        } else if (moveTargetGroups.isNotEmpty()) {
                            "Newest at top • Long-press to multi-select, or tap Move / Delete."
                        } else {
                            "Newest at top • Long-press to multi-select, or tap Delete."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }

                items(
                    items = orderedMessages,
                    key = { it.id },
                    contentType = { "history_msg" }
                ) { msg ->
                    val isSelected = msg.id in selectedMessageIds
                    val timeStr = remember(msg.id, msg.timestamp) {
                        HtmlGenerator.formatTimestamp(msg.timestamp)
                    }
                    val locationCards = remember(msg.id, msg.messageText, msg.isDeleted) {
                        if (msg.isDeleted) emptyList() else HtmlGenerator.extractLocationCardInfos(msg.messageText)
                    }
                    val mapsUrls = remember(locationCards) {
                        locationCards.map { it.mapsUrl }
                    }
                    val isGenericLocationOnly = remember(msg.id, msg.messageText, locationCards) {
                        locationCards.isEmpty() && HtmlGenerator.isGenericWhatsAppLocationCardText(msg.messageText)
                    }
                    val pendingDocMeta = remember(msg.id, msg.messageText, msg.attachments, msg.isDeleted) {
                        if (msg.attachments.isEmpty() && !msg.isDeleted) {
                            MediaSyncHelper.shouldRenderAsDocumentCardWithoutAttachment(msg.messageText)
                        } else {
                            null
                        }
                    }
                    val pollData = remember(msg.id, msg.messageText, msg.isDeleted) {
                        if (msg.isDeleted) null else PollParser.parse(msg.messageText)
                    }
                    val bodyPreview = remember(msg.id, msg.messageText, msg.attachments, mapsUrls, locationCards, isGenericLocationOnly, pendingDocMeta, pollData) {
                        if (pollData != null) return@remember ""
                        val baseText = if (pendingDocMeta != null) {
                            MediaSyncHelper.extractDocumentCaptionText(msg.messageText, pendingDocMeta)
                        } else {
                            val strippedMedia = HtmlGenerator.stripLeadingMediaEmojiWhenAttached(
                                rawText = msg.messageText,
                                attachments = msg.attachments
                            )
                            HtmlGenerator.stripLeadingPinEmojiWhenLocationAttached(
                                rawText = strippedMedia,
                                mapsUrls = mapsUrls
                            )
                        }
                        val cleaned = when {
                            pendingDocMeta != null -> baseText
                            isGenericLocationOnly -> ""
                            locationCards.isNotEmpty() -> {
                                val locQueries = HtmlGenerator.extractLocationQueries(baseText)
                                val nonRedundant = HtmlGenerator.filterNonRedundantLocationUserText(baseText, locQueries)
                                if (nonRedundant.isBlank() || HtmlGenerator.isRedundantLocationPlaceholderText(nonRedundant)) "" else nonRedundant
                            }
                            baseText.isNotBlank() -> baseText
                            else -> HtmlGenerator.formatCardPreviewText(msg, includeDeletedPrefix = false)
                        }
                        HtmlGenerator.stripSyntheticLeadingEmojiForUi(cleaned)
                    }
                    val deletedBorderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.45f)

                    val cardShape = AppDesignTokens.cardShape()
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .combinedClickable(
                                onClick = {
                                    if (isSelectionMode) {
                                        toggleMessageSelection(msg.id)
                                    }
                                },
                                onLongClick = {
                                    isSelectionMode = true
                                    selectedMessageIds = selectedMessageIds + msg.id
                                }
                            )
                            .graphicsLayer { alpha = if (msg.isDeleted) 0.78f else 1f },
                        shape = cardShape,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            AppDesignTokens.cardContainerColor()
                        },
                        border = null
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isSelectionMode) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                AppDesignTokens.innerCardContainerColor()
                                            }
                                        )
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                                val senderLabel = remember(msg.senderName) {
                                    NotificationParser.cleanSenderName(msg.senderName)
                                        .ifBlank { msg.senderName.ifBlank { "Member" } }
                                }
                                val senderColor = remember(senderLabel, isDarkTheme) {
                                    Color(SenderColorPalette.argbForSender(senderLabel, isDarkTheme))
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = senderLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            textDirection = TextDirection.Content
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                        color = senderColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (msg.isEdited) {
                                        Surface(
                                            shape = CircleShape,
                                            color = AppDesignTokens.innerCardContainerColor()
                                        ) {
                                            Text(
                                                text = "Edited",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    if (msg.isDeleted) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                                        ) {
                                            Text(
                                                text = "Deleted",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.error,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = timeStr,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                val quoteText = msg.replyToText?.trim()?.takeIf { it.isNotBlank() }
                                if (quoteText != null) {
                                    val cleanedQuoteSender = remember(msg.replyToSender) {
                                        msg.replyToSender?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                                            if (raw.equals("You", ignoreCase = true) || raw == "אני" || raw == "את/ה" || raw == "אתה" || raw == "את") {
                                                "You"
                                            } else {
                                                NotificationParser.cleanSenderName(raw).ifBlank { raw }
                                            }
                                        }
                                    }
                                    val quoteAccentColor = remember(cleanedQuoteSender, senderLabel, isDarkTheme) {
                                        Color(SenderColorPalette.argbForSender(cleanedQuoteSender ?: senderLabel, isDarkTheme))
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(IntrinsicSize.Min)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.5.dp)
                                                .fillMaxHeight()
                                                .background(quoteAccentColor)
                                        )
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            if (!cleanedQuoteSender.isNullOrBlank()) {
                                                Text(
                                                    text = cleanedQuoteSender,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        textDirection = TextDirection.Content
                                                    ),
                                                    fontWeight = FontWeight.Bold,
                                                    color = quoteAccentColor,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                text = quoteText,
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    textDirection = TextDirection.Content
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (pollData != null) {
                                    HistoryPollCard(poll = pollData)
                                }
                                if (bodyPreview.isNotBlank()) {
                                val linkColor = MaterialTheme.colorScheme.primary
                                val linkedBodyText = remember(bodyPreview, linkColor, msg.isDeleted) {
                                    val segments = HtmlGenerator.splitTextWithLinks(bodyPreview)
                                    val linkDecoration = if (msg.isDeleted) {
                                        TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                    } else {
                                        TextDecoration.Underline
                                    }
                                    buildAnnotatedString {
                                        for (segment in segments) {
                                            when (segment) {
                                                is HtmlGenerator.LinkTextSegment.Plain -> append(segment.text)
                                                is HtmlGenerator.LinkTextSegment.Url -> {
                                                    withLink(
                                                        LinkAnnotation.Url(
                                                            url = segment.url,
                                                            styles = TextLinkStyles(
                                                                style = SpanStyle(
                                                                    color = linkColor,
                                                                    textDecoration = linkDecoration
                                                                )
                                                            )
                                                        )
                                                    ) {
                                                        append(segment.displayText)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = linkedBodyText,
                                    color = if (msg.isDeleted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        textDirection = TextDirection.Content,
                                        textDecoration = if (msg.isDeleted) TextDecoration.LineThrough else null
                                    )
                                )
                                }
                                if (locationCards.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        locationCards.forEach { loc ->
                                            HistoryLocationCard(
                                                location = loc,
                                                onClick = {
                                                    val targetUrl = loc.geoUri?.takeIf { it.isNotBlank() } ?: loc.mapsUrl
                                                    openExternalHistoryLocation(context, targetUrl, loc.mapsUrl)
                                                }
                                            )
                                        }
                                    }
                                } else if (isGenericLocationOnly) {
                                    HistoryLocationCard(
                                        location = HtmlGenerator.LocationCardInfo(
                                            title = "Shared Location",
                                            subtitle = "Location shared in WhatsApp",
                                            mapsUrl = "https://www.google.com/maps",
                                            geoUri = null
                                        ),
                                        onClick = {
                                            openExternalHistoryUrl(context, "https://www.google.com/maps")
                                        }
                                    )
                                }
                                if (msg.attachments.isNotEmpty()) {
                                    val imageAttachments = remember(msg.attachments) {
                                        msg.attachments.filter { it.category == MediaCategory.IMAGES }
                                    }
                                    val otherAttachments = remember(msg.attachments) {
                                        msg.attachments.filter { it.category != MediaCategory.IMAGES }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (imageAttachments.size >= 2) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "${imageAttachments.size} photos",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "Swipe left/right",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            LazyRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                itemsIndexed(
                                                    items = imageAttachments,
                                                    key = { idx, att -> "${att.relativePath}_$idx" }
                                                ) { idx, att ->
                                                    val localFile = remember(context, groupFolderName, att.relativePath) {
                                                        resolveGroupMediaFile(context, groupFolderName, att.relativePath)
                                                    }
                                                    val cachedInline = remember(att.thumbnailDataUri) {
                                                        com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache.getCached(att.thumbnailDataUri)
                                                    }
                                                    var loadedBitmap by remember(att.thumbnailDataUri, localFile.absolutePath) {
                                                        mutableStateOf(cachedInline)
                                                    }
                                                    LaunchedEffect(att.thumbnailDataUri, localFile.absolutePath) {
                                                        if (loadedBitmap == null) {
                                                            val fromInline = com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache
                                                                .decodeAndCache(att.thumbnailDataUri)
                                                            loadedBitmap = fromInline ?: withContext(Dispatchers.IO) {
                                                                if (localFile.exists() && localFile.length() > 0L) {
                                                                    val encoded = MediaSyncHelper.encodeCompressedJpegDataUriCached(context, localFile)
                                                                    com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache
                                                                        .decodeSyncForBackground(encoded)
                                                                } else {
                                                                    null
                                                                }
                                                            }
                                                        }
                                                    }
                                                    val thumb = loadedBitmap
                                                    Box(
                                                        modifier = Modifier
                                                            .width(210.dp)
                                                            .height(164.dp)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(MaterialTheme.colorScheme.secondaryContainer)
                                                            .clickable {
                                                                openLocalGroupAttachment(context, localFile)
                                                            }
                                                    ) {
                                                        if (thumb != null) {
                                                            Image(
                                                                bitmap = thumb,
                                                                contentDescription = att.fileName,
                                                                contentScale = ContentScale.Crop,
                                                                modifier = Modifier.fillMaxSize()
                                                            )
                                                        } else {
                                                            Text(
                                                                text = "Photo: ${att.fileName}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier
                                                                    .align(Alignment.Center)
                                                                    .padding(horizontal = 10.dp)
                                                            )
                                                        }
                                                        Surface(
                                                            color = Color(0xBD0F172A),
                                                            shape = CircleShape,
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(6.dp)
                                                        ) {
                                                            Text(
                                                                text = "${idx + 1}/${imageAttachments.size}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = Color.White,
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (imageAttachments.size == 1) {
                                            val att = imageAttachments.first()
                                            val localFile = remember(context, groupFolderName, att.relativePath) {
                                                resolveGroupMediaFile(context, groupFolderName, att.relativePath)
                                            }
                                            // Strictly off-UI-thread decoding & disk I/O via shared LruCache
                                            val cachedInline = remember(att.thumbnailDataUri) {
                                                com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache.getCached(att.thumbnailDataUri)
                                            }
                                            var loadedBitmap by remember(att.thumbnailDataUri, localFile.absolutePath) {
                                                mutableStateOf(cachedInline)
                                            }
                                            LaunchedEffect(att.thumbnailDataUri, localFile.absolutePath) {
                                                if (loadedBitmap == null) {
                                                    val fromInline = com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache
                                                        .decodeAndCache(att.thumbnailDataUri)
                                                    loadedBitmap = fromInline ?: withContext(Dispatchers.IO) {
                                                        if (localFile.exists() && localFile.length() > 0L) {
                                                            val encoded = MediaSyncHelper.encodeCompressedJpegDataUriCached(context, localFile)
                                                            com.veltz_org.wadrivesync.ui.components.AsyncImageBitmapCache
                                                                .decodeSyncForBackground(encoded)
                                                        } else {
                                                            null
                                                        }
                                                    }
                                                }
                                            }
                                            val thumb = loadedBitmap
                                            if (thumb != null) {
                                                Image(
                                                    bitmap = thumb,
                                                    contentDescription = att.fileName,
                                                    contentScale = ContentScale.FillWidth,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(max = 260.dp)
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .clickable {
                                                            openLocalGroupAttachment(context, localFile)
                                                        }
                                                )
                                            } else {
                                                Surface(
                                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier.clickable {
                                                        openLocalGroupAttachment(context, localFile)
                                                    }
                                                ) {
                                                    Text(
                                                        text = "Photo: ${att.fileName}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                    )
                                                }
                                            }
                                        }
                                        otherAttachments.forEach { att ->
                                            val localFile = remember(context, groupFolderName, att.relativePath) {
                                                resolveGroupMediaFile(context, groupFolderName, att.relativePath)
                                            }
                                            Surface(
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                shape = MaterialTheme.shapes.small,
                                                modifier = Modifier.clickable {
                                                    openLocalGroupAttachment(context, localFile)
                                                }
                                            ) {
                                                Text(
                                                    text = "${att.category.folderName}: ${att.fileName}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                } else if (pendingDocMeta != null) {
                                    Surface(
                                        color = AppDesignTokens.innerCardContainerColor(),
                                        shape = RoundedCornerShape(12.dp),
                                        border = AppDesignTokens.optionalCardBorder()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            val badge = pendingDocMeta.typeBadge
                                            Text(
                                                text = "[$badge] ${pendingDocMeta.fileName}",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val subtitle = listOfNotNull(
                                                pendingDocMeta.sizeOrPages,
                                                "Not yet downloaded on phone"
                                            ).joinToString(" · ")
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                val reactionBadges = remember(msg.reactions) {
                                    ReactionFormatter.parse(msg.reactions)
                                }
                                if (reactionBadges.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        reactionBadges.forEach { badge ->
                                            Surface(
                                                shape = CircleShape,
                                                color = AppDesignTokens.innerCardContainerColor()
                                            ) {
                                                Text(
                                                    text = badge.displayText(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (!isSelectionMode) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    if (moveTargetGroups.isNotEmpty()) {
                                        IconButton(
                                            onClick = {
                                                moveTargetQuery = ""
                                                pendingMoveMessageIds = setOf(msg.id)
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                                contentDescription = "Move message to another group",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteMessages = listOf(msg) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete message",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun resolveGroupMediaFile(
    context: android.content.Context,
    groupFolderName: String,
    relativePath: String
): File {
    val rootDir = com.veltz_org.wadrivesync.data.security.PrivateEncryptedStorage.getPrivateRootDir(context)
    val safeGroupDir = File(rootDir, groupFolderName)
    return File(safeGroupDir, relativePath.replace('\\', '/').trimStart('/'))
}

private fun openLocalGroupAttachment(context: Context, file: File) {
    if (!file.exists() || !file.isFile) return
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@Composable
private fun HistoryPollCard(poll: PollData) {
    val maxOptionVotes = remember(poll) {
        poll.options.maxOfOrNull { it.votes }?.coerceAtLeast(0) ?: 0
    }
    val totalLabel = when (poll.totalVotes) {
        0 -> "No votes yet"
        1 -> "1 vote total"
        else -> "${poll.totalVotes} votes total"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = AppDesignTokens.optionalCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "POLL",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = totalLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = poll.question,
                style = MaterialTheme.typography.titleMedium.copy(
                    textDirection = TextDirection.Content
                ),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = poll.subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (poll.options.isEmpty()) {
                Text(
                    text = "Waiting for vote options...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    poll.options.forEach { opt ->
                        val ratio = if (maxOptionVotes > 0) {
                            (opt.votes.coerceAtLeast(0).toFloat() / maxOptionVotes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val votesLabel = if (opt.votes == 1) "1 vote" else "${opt.votes} votes"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (opt.isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    } else {
                                        Color.Transparent
                                    }
                                )
                                .padding(horizontal = 9.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (opt.isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                } else {
                                    Surface(
                                        modifier = Modifier.size(22.dp),
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
                                    ) {}
                                }
                                Text(
                                    text = opt.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        textDirection = TextDirection.Content
                                    ),
                                    fontWeight = if (opt.isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = votesLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (opt.isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 32.dp)
                                    .height(9.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.20f))
                            ) {
                                if (ratio > 0f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(ratio)
                                            .fillMaxHeight()
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryLocationCard(
    location: HtmlGenerator.LocationCardInfo,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = AppDesignTokens.optionalCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (location.isLive) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.error
                            ) {
                                Text(
                                    text = "LIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onError,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                        Text(
                            text = location.title.ifBlank { if (location.isLive) "Live Location" else "Shared Location" },
                            style = MaterialTheme.typography.titleSmall.copy(
                                textDirection = TextDirection.Content
                            ),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (location.subtitle.isNotBlank() && !location.subtitle.equals(location.title, ignoreCase = true)) {
                        Text(
                            text = location.subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = TextDirection.Content
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary
            ) {
                Text(
                    text = "Open in Google Maps",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
    }
}

private fun openExternalHistoryLocation(context: Context, primaryUri: String, fallbackUrl: String) {
    if (primaryUri.startsWith("geo:", ignoreCase = true)) {
        val launchedGeo = runCatching {
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse(primaryUri))
            if (context !is android.app.Activity) geoIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(geoIntent)
            true
        }.getOrDefault(false)
        if (launchedGeo) return
    }
    openExternalHistoryUrl(context, fallbackUrl)
}

private fun openExternalHistoryUrl(context: Context, url: String) {
    val geoUri = com.veltz_org.wadrivesync.data.html.HtmlGenerator.buildGeoLocationUriFromUrl(url)
    if (geoUri != null) {
        val launchedGeo = runCatching {
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri))
            if (context !is android.app.Activity) geoIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(geoIntent)
            true
        }.getOrDefault(false)
        if (launchedGeo) return
    }
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
