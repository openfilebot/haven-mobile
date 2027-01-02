package haven.mobile.feature.settings

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.platform.LocalFocusManager
import haven.mobile.core.cache.AUTOMATIC_QUOTA
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import kotlinx.coroutines.delay
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.ConfirmDialog
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.HavenSearchField
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.design.component.SettingSliderRow
import haven.mobile.core.design.component.SettingSwitchRow
import haven.mobile.core.design.component.formatBytes
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaKind
import haven.mobile.feature.identity.IdentityRow
import haven.mobile.feature.identity.IdentityViewModel

@Composable
private fun SettingsIndexRow(page: SettingsPage, summary: String?, onOpen: () -> Unit) {
    val icon = when (page) {
        SettingsPage.Identities -> Icons.Default.Group
        SettingsPage.Wallet -> Icons.Default.AccountBalanceWallet
        SettingsPage.Storage -> Icons.Default.Storage
        SettingsPage.Membership -> Icons.Default.Public
        SettingsPage.Feed -> Icons.Default.Tune
        SettingsPage.Shoutbox -> Icons.Default.ChatBubbleOutline
        SettingsPage.Security -> Icons.Default.Lock
        SettingsPage.Diagnostics -> Icons.Default.Info
        SettingsPage.Developer -> Icons.Default.BugReport
    }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
            .heightIn(min = 56.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(page.title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(
        modifier = Modifier.padding(start = 40.dp),
        thickness = HavenSpacing.hairline,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/** Which destructive confirmation is open, if any. Hoisted so scrolling cannot lose it. */
private enum class PendingAction { NONE, CLEAR_CACHE, DISCONNECT, KEEP_UNLOCKED_OFF }

@Composable
private fun BlockedUploaders(
    initial: Set<String>,
    blocked: Set<String>,
    onChange: suspend (String, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (pending == null) onClose() },
        confirmButton = {
            TextButton(enabled = pending == null, onClick = onClose) { Text("Done") }
        },
        title = { Text("Blocked uploaders") },
        text = {
            LazyColumn {
                item {
                    Text(
                        "Blocks apply only to this wallet on this device. Unblocking won't follow the uploader again.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                // Keep rows in place until Done. An accidental unblock is one tap to reverse.
                items(initial.sorted(), key = { it }) { owner ->
                    val isBlocked = owner in blocked
                    HorizontalDivider()
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text(owner, style = MaterialTheme.typography.bodySmall)
                        if (failed == owner) {
                            Text("Couldn't save. Try again.", color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(
                            modifier = Modifier.align(Alignment.End),
                            enabled = pending == null,
                            onClick = {
                                pending = owner
                                failed = null
                                scope.launch {
                                    try {
                                        onChange(owner, !isBlocked)
                                    } catch (_: IOException) {
                                        failed = owner
                                    } finally {
                                        pending = null
                                    }
                                }
                            },
                        ) {
                            Text(
                                when {
                                    pending == owner -> "Saving…"
                                    isBlocked -> "Unblock"
                                    else -> "Block again"
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

/** Display label for a media-kind switch in the Feed section. */
private fun MediaKind.feedKindLabel(): String = when (this) {
    MediaKind.VIDEO -> "Video"
    MediaKind.AUDIO -> "Audio"
    MediaKind.IMAGE -> "Images"
    MediaKind.DOCUMENT -> "Documents"
    MediaKind.FILE -> "Files"
}

/** How long a one-shot settings outcome stays on screen before it clears itself. */
private const val SETTINGS_MESSAGE_MILLIS = 4_000L

/**
 * Transient outcome notice under the top bar (same auto-dismiss pattern as the
 * feed's unavailable notice): the message is shown for a few seconds, then
 * consumed so it does not reappear on the next recomposition.
 */
@Composable
private fun SettingsMessageNotice(message: String, onDismiss: () -> Unit) {
    LaunchedEffect(message) {
        delay(SETTINGS_MESSAGE_MILLIS)
        onDismiss()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
        )
    }
}

/** A setting's name and what it does, with its choices after or under it (Songbook's SettingText). */
@Composable
private fun SettingTextBlock(title: String, description: String?) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (description != null) {
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A setting where any number of choices can be on at once, as chips (Songbook's SettingMultiChoice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingMultiChoiceChips(
    title: String,
    description: String?,
    options: List<String>,
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingTextBlock(title = title, description = description)
        Spacer(Modifier.height(HavenSpacing.sm))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
        ) {
            options.forEachIndexed { index, option ->
                FilterChip(
                    selected = index in selected,
                    onClick = { onToggle(index) },
                    label = { Text(text = option, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }
    }
}

/** A setting with a few fixed choices, one of which is in force, as chips (Songbook's SettingChoice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingChoiceChips(
    title: String,
    description: String?,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SettingTextBlock(title = title, description = description)
        Spacer(Modifier.height(HavenSpacing.sm))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
        ) {
            options.forEachIndexed { index, option ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    label = { Text(text = option, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }
    }
}

/**
 * Settings.
 *
 * Destructive actions live here (clear cache, stop-keeping-unlocked, disconnect-and-wipe), so
 * each one confirms first, and every confirmation says what will actually be destroyed rather
 * than "are you sure?".
 *
 * The dialog flags are `rememberSaveable` at screen level. They previously lived inside
 * `LazyColumn` item lambdas, where `remember` is scoped to a composition that is thrown away when
 * the item scrolls out of view — a dialog could be dismissed by scrolling, and the flag reset
 * behind the user's back.
 */
@Composable
fun SettingsScreen(
    navController: NavController,
    onNavigateBack: () -> Unit,
    onOpenDebug: (() -> Unit)? = null,
    showDebugEntry: Boolean = false,
    onOpenShoutbox: (() -> Unit)? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
    identityViewModel: IdentityViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val blockWallet = state.walletAddress?.takeIf { it.isNotBlank() }
    var reviewing by remember(blockWallet) { mutableStateOf<Set<String>?>(null) }
    val blocked = if (blockWallet == null) emptySet() else key(blockWallet) {
        val owners by remember(blockWallet) { viewModel.blockedUploaders(blockWallet) }
            .collectAsState(initial = emptySet())
        reviewing?.let { initial ->
            BlockedUploaders(
                initial = initial,
                blocked = owners,
                onChange = { owner, value -> viewModel.changeBlock(blockWallet, owner, value) },
                onClose = { reviewing = null },
            )
        }
        owners
    }
    val identityState by identityViewModel.uiState.collectAsState()
    val isDeviceIdentity by viewModel.isDeviceIdentity.collectAsState()
    val deviceBackupConfirmed by viewModel.deviceBackupConfirmed.collectAsState()
    val recoveryWords by viewModel.recoveryWords.collectAsState()
    // Settings search query (section-granular filter, see SETTINGS_SECTION_KEYWORDS).
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    val showDeveloper = showDebugEntry && onOpenDebug != null
    val visibleSections = remember(settingsQuery, showDeveloper, isDeviceIdentity) {
        matchingSettingsSections(settingsQuery, showDeveloper, isDeviceIdentity)
    }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val section = settingsDestination(selectedKey, visibleSections)
    val focus = LocalFocusManager.current
    val settingsListState = rememberLazyListState()
    val detailState = key(section) { rememberLazyListState() }
    val goBack: () -> Unit = {
        when {
            section != null -> selectedKey = null
            settingsQuery.isNotEmpty() -> settingsQuery = ""
            else -> onNavigateBack()
        }
    }
    BackHandler(enabled = section != null || settingsQuery.isNotEmpty(), onBack = goBack)
    // Typing a query filters sections above/below the viewport: keep the search
    // field (item 0) in view so results appear under the reader's fingers
    // instead of somewhere off-screen.
    LaunchedEffect(settingsQuery) {
        if (settingsQuery.isNotEmpty()) settingsListState.scrollToItem(0)
    }
    // Hoisted out of the LazyColumn item (see the screen doc): draft text that
    // resets whenever the stored room changes, survives scrolling while typing.
    var roomUrlDraft by remember(state.shoutboxRoomUrl) {
        mutableStateOf(state.shoutboxRoomUrl)
    }
    val clipboard = LocalClipboardManager.current

    // The installed build's real identity (CI stamps versionCode/versionName from
    // the release tag), read once — the footer used to hard-code "0.1.0".
    val context = androidx.compose.ui.platform.LocalContext.current
    val appVersionLabel = remember {
        runCatching {
            val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            // longVersionCode is API 28+; minSdk is 26 (lint NewApi caught this).
            val versionCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "OpenFileBot Mobile ${info.versionName} ($versionCode)"
        }.getOrDefault("OpenFileBot Mobile")
    }

    var pending by rememberSaveable { mutableStateOf(PendingAction.NONE) }

    // Recovery-phrase export: the system screen-lock prompt gates the reveal,
    // and the phrase dialog runs under FLAG_SECURE with no copy path at all.
    var exportError by remember { mutableStateOf<String?>(null) }
    val confirmLockLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            viewModel.revealRecoveryWords()
        }
    }
    val activity = context as? android.app.Activity
    DisposableEffect(recoveryWords != null) {
        if (recoveryWords != null) {
            activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (recoveryWords != null) {
                activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                viewModel.clearRecoveryWords()
            }
        }
    }
    recoveryWords?.let { words ->
        AlertDialog(
            onDismissRequest = { viewModel.clearRecoveryWords() },
            title = { Text("Recovery phrase") },
            text = {
                Column {
                    Text(
                        text = "Anyone with these words controls this device identity. " +
                            "Write them down offline; never share or photograph them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(HavenSpacing.md))
                    words.chunked(3).forEachIndexed { rowIndex, row ->
                        Row {
                            row.forEachIndexed { colIndex, word ->
                                val index = rowIndex * 3 + colIndex + 1
                                Text(
                                    text = "$index. $word",
                                    style = HavenTheme.text.mono,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        Spacer(Modifier.height(HavenSpacing.xs))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmBackupDone() }) { Text("I've written it down") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearRecoveryWords() }) { Text("Not yet") }
            },
        )
    }

    // Slider positions are local while dragging so the thumb tracks the finger at 60fps; the
    // value is committed to DataStore once, on release.
    var quotaGiB by rememberSaveable { mutableStateOf<Float?>(null) }
    var ttlDays by rememberSaveable { mutableStateOf<Float?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        HavenTopBar(
            title = section?.title ?: "Profile",
            onBack = goBack,
        )

        if (state.isWorking) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }

        state.message?.let { msg ->
            SettingsMessageNotice(message = msg, onDismiss = { viewModel.consumeMessage() })
        }

        LazyColumn(
            state = if (section == null) settingsListState else detailState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = HavenSpacing.gutter,
                end = HavenSpacing.gutter,
                top = HavenSpacing.md,
                bottom = HavenSpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(if (section == null) 0.dp else HavenSpacing.md),
        ) {
            if (section == null) item(key = "search") {
                HavenSearchField(
                    value = settingsQuery,
                    onValueChange = { settingsQuery = it },
                    placeholder = "Search settings",
                )
                if (settingsQuery.isNotBlank() && visibleSections.isNotEmpty()) {
                    val count = visibleSections.size
                    Text(
                        text = if (count == 1) "1 matching section" else "$count matching sections",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = HavenSpacing.sm),
                    )
                }
            }

            if (section == null) {
                items(visibleSections, key = { "index:$it" }) { id ->
                    val destination = SettingsPage.entries.first { it.id == id }
                    val summary = when (destination) {
                        SettingsPage.Identities -> identityState.active?.displayLabel
                        SettingsPage.Storage -> state.usage?.let { formatBytes(it.usedBytes) + " used" }
                        SettingsPage.Feed -> blocked.takeIf { it.isNotEmpty() }?.let { "${it.size} blocked" }
                        SettingsPage.Security -> if (isDeviceIdentity && !deviceBackupConfirmed) "Backup needed" else null
                        else -> null
                    }
                    SettingsIndexRow(destination, summary) {
                        focus.clearFocus()
                        selectedKey = id
                    }
                }
            }

            if (section == null && visibleSections.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Default.SearchOff,
                        title = "No settings match \u201c$settingsQuery\u201d",
                        body = "Try a different word — storage, feed, wallet, security\u2026",
                        actionLabel = "Clear search",
                        onAction = { settingsQuery = "" },
                    )
                }
            }

            if (section == SettingsPage.Identities) item(key = "identities") {
                if (identityState.identities.isEmpty()) {
                    Text(
                        text = "No wallet connected yet. Connect one to create your first identity.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    identityState.identities.forEach { identity ->
                        IdentityRow(
                            identity = identity,
                            isActive = identity.id == identityState.active?.id,
                            isLive = identityState.isLive,
                            onSwitch = { identityViewModel.switchTo(identity.address) },
                            onRename = { label -> identityViewModel.rename(identity.address, label) },
                            onRemove = { identityViewModel.removeIdentity(identity.address) },
                        )
                    }
                }
                Spacer(Modifier.height(HavenSpacing.sm))
                androidx.compose.material3.FilledTonalButton(
                    onClick = { identityViewModel.addIdentity() },
                    enabled = !identityState.working,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (identityState.working) "Waiting for wallet…" else "Add identity")
                }
                if (identityState.active != null && !identityState.isLive) {
                    Spacer(Modifier.height(HavenSpacing.sm))
                    androidx.compose.material3.OutlinedButton(
                        onClick = { identityViewModel.reconnect() },
                        enabled = !identityState.working,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Reconnect ${identityState.active?.displayLabel} to sign")
                    }
                }
                identityState.message?.let { msg ->
                    LaunchedEffect(msg) {
                        delay(SETTINGS_MESSAGE_MILLIS)
                        identityViewModel.consumeMessage()
                    }
                    Spacer(Modifier.height(HavenSpacing.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (identityState.messageIsError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { identityViewModel.consumeMessage() },
                            modifier = Modifier.size(HavenSpacing.touchTarget),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss message",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (section == SettingsPage.Wallet) item(key = "wallet") {
                val address = state.walletAddress
                if (address == null) {
                    Text(
                        text = "No wallet connected",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoIdentifier(
                            value = address,
                            full = false,
                            head = 10,
                            tail = 8,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { clipboard.setText(AnnotatedString(address)) }) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy wallet address",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (section == SettingsPage.Storage) item(key = "storage") {

                val usage = state.usage
                if (usage != null) {
                    val fraction = if (usage.quotaBytes > 0) {
                        (usage.usedBytes.toFloat() / usage.quotaBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    Text(
                        text = "${formatBytes(usage.usedBytes)} of ${formatBytes(usage.quotaBytes)} used" +
                            " \u00b7 ${usage.itemCount} pieces",
                        style = HavenTheme.text.figure,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(HavenSpacing.sm))
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                    Spacer(Modifier.height(HavenSpacing.lg))
                }

                val automatic = state.quotaBytes == AUTOMATIC_QUOTA
                SettingSwitchRow(
                    title = "Size automatically",
                    supporting = "Uses up to half of the free space, between 0.5 and 16 GB.",
                    checked = automatic,
                    onCheckedChange = { enabled ->
                        quotaGiB = null
                        viewModel.setAutomaticQuota(enabled)
                    },
                )
                if (!automatic) {
                    Spacer(Modifier.height(HavenSpacing.md))
                    SettingSliderRow(
                        title = "Cache limit",
                        valueLabel = "${"%.1f".format(quotaGiB ?: state.quotaBytes.toGiB())} GiB",
                        value = quotaGiB ?: state.quotaBytes.toGiB(),
                        range = MIN_QUOTA_GIB..MAX_QUOTA_GIB,
                        supporting = "Hard cap on cached content for this wallet.",
                        onValueChange = { quotaGiB = it },
                        onValueChangeFinished = {
                            quotaGiB?.let { viewModel.setQuotaBytes(it.gibToBytes()) }
                        },
                    )
                }
                Spacer(Modifier.height(HavenSpacing.md))
                SettingSwitchRow(
                    title = "Keep unlocked content on this device",
                    supporting = "Gated items are saved decrypted the first time you open them, so " +
                        "they open again without an unlock or a connection. Saved items stay " +
                        "playable even if you later no longer meet the gate. Turning this off " +
                        "deletes them.",
                    checked = state.keepUnlocked,
                    // Turning off deletes every decrypted copy on the spot - a
                    // destructive action like the others below, so it confirms
                    // first instead of firing from the switch (stays on meanwhile).
                    onCheckedChange = { enabled ->
                        if (enabled) viewModel.setKeepUnlocked(true)
                        else pending = PendingAction.KEEP_UNLOCKED_OFF
                    },
                )
                Spacer(Modifier.height(HavenSpacing.md))
                SettingSliderRow(
                    title = "Keep content for",
                    valueLabel = "${(ttlDays ?: state.ttlDays.toFloat()).toInt()} days",
                    value = ttlDays ?: state.ttlDays.toFloat(),
                    range = MIN_TTL_DAYS..MAX_TTL_DAYS,
                    steps = 0,
                    supporting = "Pieces untouched for longer than this are evicted.",
                    onValueChange = { ttlDays = it },
                    onValueChangeFinished = {
                        ttlDays?.let { viewModel.setTtlDays(it.toInt()) }
                    },
                )
                Spacer(Modifier.height(HavenSpacing.md))
                SettingChoiceChips(
                    title = "Room for what is ready to play",
                    description = "Opening something gated makes a decrypted copy for the player to read. " +
                        "The copies are dropped oldest first, never the ones in the current feed " +
                        "window, and can always be made again. A long video needs as much room here " +
                        "as its file.",
                    options = SPOOL_CHOICES.map(::formatBytes),
                    selectedIndex = nearestIndex(SPOOL_CHOICES, state.spoolBudgetBytes),
                    onSelect = { viewModel.setSpoolBudgetBytes(SPOOL_CHOICES[it]) },
                )
                Spacer(Modifier.height(HavenSpacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
                    OutlinedButton(
                        onClick = { pending = PendingAction.CLEAR_CACHE },
                        enabled = state.walletAddress != null && !state.isWorking,
                        modifier = Modifier.height(HavenSpacing.touchTarget),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Clear cached content")
                    }
                }
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    // No "clear expired" button: foc owns TTL accounting and evicts on its own
                    // read/write path. A button here could only either lie or delete everything —
                    // which is precisely what the previous implementation did.
                    text = "Expired pieces are evicted automatically once past the limit above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Songbook's combined access panel: which chains membership is checked on, what
            // that costs, and the Filecoin network uploads are fetched from — one section,
            // because both are "where does this device ask about what you hold".
            if (section == SettingsPage.Membership) item(key = "membership") {
                SettingMultiChoiceChips(
                    title = "Check membership on",
                    description = "A gate's rule names a chain. Each chain here is one more place this " +
                        "wallet's holdings are read at every refresh. A gate on a chain that is off " +
                        "shows as not checked.",
                    options = HavenChain.entries.map { chain ->
                        if (chain.isTestnet) "${chain.label} (test network)" else chain.label
                    },
                    selected = HavenChain.entries.indices
                        .filter { HavenChain.entries[it] in state.enabledChains }
                        .toSet(),
                    onToggle = { index -> viewModel.toggleChain(HavenChain.entries[index]) },
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    text = "In-app trading follows these networks: a gate token trades on its own " +
                        "chain when that chain is on here, otherwise on Arbitrum (the default) or the " +
                        "first network above. The trade panel can switch networks per trade.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.md))
                Text(
                    text = "Access follows membership, but not to the second. Membership is read at each " +
                        "refresh, and what this device has already unlocked stays playable until it " +
                        "leaves the cache. Losing a gate asset does not reach into this device and " +
                        "take things back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.lg))
                SettingChoiceChips(
                    title = "Filecoin network",
                    description = "Where uploads are fetched from. Automatic follows each upload's own " +
                        "record. This one setting is for the whole app, not per identity.",
                    options = listOf("Automatic", "Mainnet", "Calibration (test)"),
                    selectedIndex = when (state.focNetwork) {
                        FocNetworkChoice.AUTOMATIC -> 0
                        FocNetworkChoice.MAINNET -> 1
                        FocNetworkChoice.CALIBRATION -> 2
                    },
                    onSelect = { index ->
                        viewModel.setFocNetwork(
                            when (index) {
                                1 -> FocNetworkChoice.MAINNET
                                2 -> FocNetworkChoice.CALIBRATION
                                else -> FocNetworkChoice.AUTOMATIC
                            },
                        )
                    },
                )
            }

            if (section == SettingsPage.Feed) item(key = "feed") {
                if (blocked.isNotEmpty()) {
                    OutlinedButton(onClick = { reviewing = blocked }) {
                        Text("Blocked uploaders (${blocked.size})")
                    }
                }
                Spacer(Modifier.height(HavenSpacing.sm))
                SettingSwitchRow(
                    title = "Show only what I hold",
                    supporting = "Hide locked items from the feed. Only media your wallet can " +
                        "open — your uploads, ungated posts, and anything whose gate asset " +
                        "you hold — is shown.",
                    checked = state.onlyHeldInFeed,
                    onCheckedChange = viewModel::setOnlyHeldInFeed,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                SettingSwitchRow(
                    title = "Hide watched items",
                    supporting = "Once you've opened something and didn't heart it, it leaves " +
                        "the feed. Hearted items stay, watched or not.",
                    checked = state.hideSeenInFeed,
                    onCheckedChange = viewModel::setHideSeenInFeed,
                )
                Spacer(Modifier.height(HavenSpacing.lg))
                Text(
                    text = "Media types shown in the feed. Everything is on by default — " +
                        "switch one off to keep that kind out of the feed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.md))
                MediaKind.entries.forEach { kind ->
                    SettingSwitchRow(
                        title = kind.feedKindLabel(),
                        checked = kind in state.feedMediaKinds,
                        onCheckedChange = { viewModel.toggleFeedMediaKind(kind) },
                    )
                    Spacer(Modifier.height(HavenSpacing.sm))
                }
                if (state.feedMediaKinds.size < MediaKind.entries.size) {
                    TextButton(onClick = viewModel::showAllFeedMediaKinds) {
                        Text("Show all types")
                    }
                }
            }

            if (section == SettingsPage.Shoutbox) item(key = "shoutbox") {
                Text(
                    text = "The XMTP room the community chat joins. The default is the public " +
                        "room; point this at another room URL to meet elsewhere. Asking for " +
                        "media in the room — say \u201cfeed\u201d followed by what you're looking for — " +
                        "gets a reply judged by your wallet's holdings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.md))
                OutlinedTextField(
                    value = roomUrlDraft,
                    onValueChange = { roomUrlDraft = it },
                    label = { Text("Room URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { viewModel.setShoutboxRoomUrl(roomUrlDraft) },
                        enabled = roomUrlDraft.trim() != state.shoutboxRoomUrl,
                    ) {
                        Text("Save room")
                    }
                    if (state.shoutboxRoomUrl != haven.mobile.core.cache.mirror.DEFAULT_SHOUTBOX_ROOM_URL) {
                        Spacer(Modifier.width(HavenSpacing.sm))
                        TextButton(onClick = viewModel::resetShoutboxRoomUrl) {
                            Text("Reset to default")
                        }
                    }
                }
                if (onOpenShoutbox != null) {
                    Spacer(Modifier.height(HavenSpacing.sm))
                    androidx.compose.material3.OutlinedButton(
                        onClick = onOpenShoutbox,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open shoutbox")
                    }
                }
            }

            if (section == SettingsPage.Security) item(key = "security") {
                SettingSwitchRow(
                    title = "Wipe on disconnect",
                    supporting = "Remove this wallet's cached content and metadata when disconnecting.",
                    checked = state.clearOnDisconnect,
                    onCheckedChange = viewModel::setClearOnDisconnect,
                )
                if (isDeviceIdentity) {
                    Spacer(Modifier.height(HavenSpacing.md))
                    OutlinedButton(
                        onClick = {
                            val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
                            @Suppress("DEPRECATION")
                            val intent = keyguard?.createConfirmDeviceCredentialIntent(
                                "Export recovery phrase",
                                "Confirm your screen lock to show the 12 words for this device identity.",
                            )
                            if (intent == null) {
                                exportError = "Set a screen lock first — the phrase is only shown after it."
                            } else {
                                exportError = null
                                confirmLockLauncher.launch(intent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Export recovery phrase")
                    }
                    Text(
                        text = "The 12 words that recover this device identity in any Ethereum wallet. " +
                            "Shown only after your screen lock, never copied.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!deviceBackupConfirmed) {
                        Spacer(Modifier.height(HavenSpacing.xs))
                        Text(
                            text = "Not backed up yet. Anything deposited to this wallet is only on this " +
                                "phone until you write the phrase down — losing the phone loses the funds.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    exportError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Spacer(Modifier.height(HavenSpacing.md))
                Button(
                    onClick = { pending = PendingAction.DISCONNECT },
                    enabled = state.walletAddress != null && !state.isWorking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(HavenSpacing.touchTarget),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text("Disconnect wallet")
                }
            }

            if (section == SettingsPage.Diagnostics) item(key = "diagnostics") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (state.recentEvents.isNotEmpty()) {
                        // Share the whole session log (the list below is capped
                        // for display) instead of making the reader transcribe
                        // it or reach for adb to describe a problem.
                        TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "OpenFileBot diagnostics")
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    diagnosticsShareText(appVersionLabel, state.recentEvents),
                                )
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                            }
                        }) { Text("Share log") }
                        TextButton(onClick = { viewModel.clearEvents() }) { Text("Clear") }
                    }
                }
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    // Named for what it is: a support aid, not a feature. It stays last on the screen
                    // and holds nothing that outlives the session.
                    text = if (state.recentEvents.isEmpty()) {
                        "Nothing recorded this session. If something goes wrong, the detail appears " +
                            "here so you can describe it."
                    } else {
                        "Kept in memory for this session only, to help describe a problem."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (section == SettingsPage.Diagnostics) {
                items(items = state.recentEvents.take(MAX_VISIBLE_EVENTS)) { entry ->
                    Text(
                        text = entry,
                        style = HavenTheme.text.monoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }

            if (section == SettingsPage.Developer && onOpenDebug != null) {
                item(key = "developer") {
                    androidx.compose.material3.OutlinedButton(
                        onClick = onOpenDebug,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(HavenSpacing.sm))
                        Text("Debug tools")
                    }
                }
            }

            if (section == null && settingsQuery.isBlank()) item(key = "about") {
                Spacer(Modifier.height(HavenSpacing.md))
                HorizontalDivider(
                    thickness = HavenSpacing.hairline,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Spacer(Modifier.height(HavenSpacing.md))
                Text(
                    text = appVersionLabel,
                    style = HavenTheme.text.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Content keys are stored encrypted on this device only. Nothing is backed up off device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    when (pending) {
        PendingAction.NONE -> Unit

        PendingAction.CLEAR_CACHE -> ConfirmDialog(
            title = "Clear cached content?",
            body = "Every cached piece for this wallet is deleted. Anything you open again will be " +
                "re-fetched and re-decrypted, which needs a connection.",
            confirmLabel = "Clear",
            onConfirm = {
                pending = PendingAction.NONE
                viewModel.clearCache()
            },
            onDismiss = { pending = PendingAction.NONE },
        )

        PendingAction.KEEP_UNLOCKED_OFF -> ConfirmDialog(
            title = "Stop keeping unlocked content?",
            body = "Decrypted copies saved on this device will be deleted now. Anything you " +
                "open again will be fetched and decrypted on open, so offline playback " +
                "needs a connection until then.",
            confirmLabel = "Remove them",
            onConfirm = {
                pending = PendingAction.NONE
                viewModel.setKeepUnlocked(false)
            },
            onDismiss = { pending = PendingAction.NONE },
        )

        PendingAction.DISCONNECT -> ConfirmDialog(
            title = "Disconnect wallet?",
            body = if (state.clearOnDisconnect) {
                "Keys are wiped, and this wallet's cached content and local library are " +
                    "deleted. You will need to reconnect and re-fetch."
            } else {
                "Keys are wiped and the session ends. Cached content is kept because " +
                    "\u201cWipe on disconnect\u201d is off."
            },
            confirmLabel = "Disconnect",
            onConfirm = {
                pending = PendingAction.NONE
                viewModel.disconnect()
            },
            onDismiss = { pending = PendingAction.NONE },
        )
    }
}

private const val MAX_VISIBLE_EVENTS = 20
private const val MIN_QUOTA_GIB = 0.5f
private const val MAX_QUOTA_GIB = 20f
private const val MIN_TTL_DAYS = 1f
private const val MAX_TTL_DAYS = 90f
private const val BYTES_PER_GIB = 1024L * 1024L * 1024L

private fun Long.toGiB(): Float = (this.toDouble() / BYTES_PER_GIB).toFloat()
private fun Float.gibToBytes(): Long = (this.toDouble() * BYTES_PER_GIB).toLong()

/** Staged-plaintext budgets offered in Storage (Songbook's spool choices). */
private val SPOOL_CHOICES: List<Long> = listOf(1L, 2L, 4L, 8L, 16L, 32L).map { it * BYTES_PER_GIB }

/** The choice closest to [value], so a value set elsewhere still shows a selection. */
private fun nearestIndex(choices: List<Long>, value: Long): Int =
    choices.indices.minByOrNull { kotlin.math.abs(choices[it] - value) } ?: 0
