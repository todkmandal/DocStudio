package com.docstudio.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import java.io.File
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.PrintDefaults
import com.docstudio.core.datastore.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    onOpenSetup: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val softwareBusy by viewModel.softwareBusy.collectAsStateWithLifecycle()
    val softwareNotice by viewModel.softwareNotice.collectAsStateWithLifecycle()
    val softwareError by viewModel.softwareError.collectAsStateWithLifecycle()
    val shareFilePath by viewModel.shareFilePath.collectAsStateWithLifecycle()
    val shareRequest by viewModel.shareRequest.collectAsStateWithLifecycle()
    var copiedLink by remember { mutableStateOf(false) }
    var copiedRelay by remember { mutableStateOf(false) }
    LaunchedEffect(shareRequest) {
        if (shareRequest > 0 && shareFilePath != null) {
            try {
                val file = File(shareFilePath!!)
                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "DocStudio PC Agent — shop PC par chalao, phir app me pairing token daalo.")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "Share PC agent"))
            } catch (_: Exception) {
                // Notice text neeche dikhta rahega.
            }
        }
    }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var lastDialogVersion by remember { mutableStateOf<String?>(null) }

    // Automatically notify once when a newer version is found.
    LaunchedEffect(updateState) {
        val state = updateState
        if (state is UpdateCheckState.Available && lastDialogVersion != state.update.versionName) {
            lastDialogVersion = state.update.versionName
            showUpdateDialog = true
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text("Settings") }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            (updateState as? UpdateCheckState.Available)?.let { state ->
                UpdateAvailableBanner(
                    update = state.update,
                    onDownload = { openPlayStore(context, uriHandler) },
                )
            }

            SettingsSection(title = "Shop setup") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (uiState.setupCompleted) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (uiState.setupCompleted) "One-time setup complete" else "One-time setup pending",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = if (uiState.setupCompleted) {
                            "Shop profile, connection mode, PC agent and print defaults are saved. Re-open the wizard anytime to change them."
                        } else {
                            "Set up your shop profile, offline/online mode, shop PC agent, default printer and print defaults in one guided flow."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val status = buildList {
                        add(modeShortLabel(uiState.connectionMode))
                        add(if (uiState.agentPaired) "PC agent paired" else "PC agent not paired")
                        add(
                            when {
                                !uiState.relayPaired -> "relay not paired"
                                uiState.relayShopName.isNotBlank() -> "relay: ${uiState.relayShopName}"
                                else -> "relay paired"
                            },
                        )
                    }.joinToString(" · ")
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Button(
                        onClick = onOpenSetup,
                        enabled = !uiState.isLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (uiState.setupCompleted) "Open shop setup again" else "Continue shop setup")
                    }
                }
            }

            SettingsSection(title = "Connection mode") {
                Column(modifier = Modifier.selectableGroup()) {
                    ConnectionMode.entries.forEach { mode ->
                        ModeOptionRow(
                            mode = mode,
                            selected = uiState.connectionMode == mode,
                            enabled = !uiState.isLoading,
                            onSelect = { viewModel.setConnectionMode(mode) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Offline uses only the shop Wi-Fi / PC agent and Android print. Online adds the Cloudflare relay, QR intake and Received files. Both transports stay available in Print preview.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSection(title = "PC agent software") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (uiState.agentPaired) {
                        Text(
                            text = buildString {
                                append("Paired: ")
                                append(uiState.agentName.ifBlank { uiState.agentHost })
                                if (uiState.agentHost.isNotBlank()) {
                                    append(" · ").append(uiState.agentHost)
                                    if (uiState.agentPort > 0) append(":").append(uiState.agentPort)
                                }
                                if (uiState.agentHost.isNotBlank()) {
                                    append("\nPC editor: http://").append(uiState.agentHost)
                                    append(":").append(uiState.agentPort.takeIf { it > 0 } ?: 47820)
                                    append("/editor (PC browser me kholo)")
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            text = "PC agent paired nahi hai. Shop setup se PC par chal raha agent connect karo — uske baad Download/Share buttons yahi chalenge, aur PC software alag se khojne ki zarurat nahi padegi.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = viewModel::downloadAgentSoftware,
                            enabled = uiState.agentPaired && !softwareBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download agent")
                        }
                        OutlinedButton(
                            onClick = viewModel::shareAgentSoftware,
                            enabled = uiState.agentPaired && !softwareBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share agent")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(PC_AGENT_DOWNLOAD_URL))
                                copiedLink = true
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy download link")
                        }
                        OutlinedButton(
                            onClick = { openDownload(uriHandler, PC_AGENT_DOWNLOAD_URL) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Open download link")
                        }
                    }
                    if (copiedLink) {
                        Text(
                            text = "Download link copy ho gaya.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (softwareBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Agent file mil rahi hai…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    softwareNotice?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    softwareError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Text(
                        text = "Download/Share se wahi exe milegi jo paired PC par chal rahi hai. Copy-link wala button GitHub Release se latest Windows agent deta hai.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Mobile ↔ PC connect kaise karein?",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "OFFLINE (bina internet, sirf shop Wi-Fi):\n" +
                            "1. PC par agent chalao (double-click, ya -install se auto-start set karo).\n" +
                            "2. Phone ko usi Wi-Fi/hotspot par lao.\n" +
                            "3. Shop setup me Search PC agents dabao, ya PC editor ka Mobile pairing QR photo upload karo, ya token daalo.\n" +
                            "4. Printer chuno aur Enable auto-start dabao — ab Print preview se seedha is PC par fast print hoga.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "ONLINE (kahin se bhi file mangani ho):\n" +
                            "1. Upar Connection mode me Online chuno aur relay pair karo.\n" +
                            "2. PC par neeche wala relay command chalao (token shop-credentials file se milega).\n" +
                            "3. Shop QR poster print karo — customer scan karke photo/file bhejega.\n" +
                            "4. File app ke Received files me dikhegi; wahan se Edit / Print / Share / Export kabhi bhi karo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (uiState.relayPaired) {
                        val relayCommand = "docstudio-agent.exe -relay-url ${uiState.relayBaseUrl} " +
                            "-relay-shop ${uiState.relayShopId} -relay-token <SHOP_AGENT_TOKEN> -install"
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(relayCommand))
                                copiedRelay = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Copy PC relay command")
                        }
                        if (copiedRelay) {
                            Text(
                                text = "Relay command copy ho gaya — PC par paste karke <SHOP_AGENT_TOKEN> ki jagah asli token bharo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        Text(
                            text = "Relay pair karte hi yahan PC ke liye ready-made relay command milega.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            SettingsSection(title = "Print defaults") {
                PrintDefaultsEditor(
                    defaults = uiState.printDefaults,
                    enabled = !uiState.isLoading,
                    onChange = viewModel::updatePrintDefaults,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Applied to new PC agent, cloud relay and direct IPP print jobs. You can still change copies, colour or duplex for a single job in Print preview.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSection(title = "Appearance") {
                Column(modifier = Modifier.selectableGroup()) {
                    ThemeMode.entries.forEach { mode ->
                        ThemeOptionRow(
                            mode = mode,
                            selected = uiState.themeMode == mode,
                            enabled = !uiState.isLoading,
                            onSelect = { viewModel.setThemeMode(mode) },
                        )
                    }
                }
            }

            SettingsSection(title = "Updates") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Installed version: ${viewModel.currentVersionName}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    when (val state = updateState) {
                        UpdateCheckState.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Checking for a newer version…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        UpdateCheckState.NoSource -> Text(
                            text = "Automatic check is ready. Pair a cloud relay shop or build with an update manifest URL to receive new-version alerts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        is UpdateCheckState.UpToDate -> Text(
                            text = "You're on the latest version (${state.latestVersionName}). Checked automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        is UpdateCheckState.Available -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "New version ${state.update.versionName} is available (installed ${viewModel.currentVersionName}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (state.update.notes.isNotBlank()) {
                                Text(
                                    text = state.update.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = { openPlayStore(context, uriHandler) },
                            ) {
                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Play Store par update karo")
                            }
                        }
                        is UpdateCheckState.Failed -> Text(
                            text = "${state.message} You can keep using the app offline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    OutlinedButton(
                        onClick = viewModel::checkForUpdates,
                        enabled = updateState != UpdateCheckState.Checking,
                    ) {
                        Text("Check again")
                    }
                }
            }

            SettingsSection(title = "Data & privacy") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Projects, imported files and exports are deleted automatically after 24 hours.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Your files stay on this device unless you choose to share or print them. No account is required.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SettingsSection(title = "About") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "DocStudio",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Photo & document editing with accurate printing for print shops and cyber cafés.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Version ${viewModel.currentVersionName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showUpdateDialog) {
        val state = updateState as? UpdateCheckState.Available
        if (state != null) {
            AlertDialog(
                onDismissRequest = { showUpdateDialog = false },
                icon = { Icon(Icons.Rounded.SystemUpdate, contentDescription = null) },
                title = { Text("Update available") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "DocStudio ${state.update.versionName} is newer than your installed version " +
                                "${viewModel.currentVersionName}.",
                        )
                        if (state.update.notes.isNotBlank()) Text(state.update.notes)
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showUpdateDialog = false
                            openPlayStore(context, uriHandler)
                        },
                    ) {
                        Text("Play Store par update karo")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showUpdateDialog = false }) {
                        Text("Later")
                    }
                },
            )
        } else {
            showUpdateDialog = false
        }
    }
}

private fun openDownload(uriHandler: androidx.compose.ui.platform.UriHandler, url: String) {
    if (url.isNotBlank()) runCatching { uriHandler.openUri(url) }
}

/** App updates come only from the Play Store now (no external APK link in-app). */
private fun openPlayStore(context: android.content.Context, uriHandler: androidx.compose.ui.platform.UriHandler) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.docstudio.app")),
        )
    } catch (_: Exception) {
        openDownload(uriHandler, "https://play.google.com/store/apps/details?id=com.docstudio.app")
    }
}

@Composable
private fun UpdateAvailableBanner(
    update: AppUpdateManifest,
    onDownload: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Update available",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "DocStudio ${update.versionName} is ready to install",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (update.notes.isNotBlank()) {
                Text(text = update.notes, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = onDownload,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Play Store par update karo")
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun ThemeOptionRow(
    mode: ThemeMode,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                text = themeLabel(mode),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = themeDescription(mode),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun themeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "System default"
    ThemeMode.LIGHT -> "Light"
    ThemeMode.DARK -> "Dark"
}

private fun themeDescription(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "Follow your device's appearance"
    ThemeMode.LIGHT -> "Always use the light theme"
    ThemeMode.DARK -> "Always use the dark theme"
}

@Composable
private fun ModeOptionRow(
    mode: ConnectionMode,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Icon(
            imageVector = if (mode == ConnectionMode.OFFLINE) Icons.Rounded.Wifi else Icons.Rounded.Cloud,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text = if (mode == ConnectionMode.OFFLINE) "Offline (LAN only)" else "Online (Cloud relay + LAN)",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = if (mode == ConnectionMode.OFFLINE) {
                    "PC agent and system print without internet"
                } else {
                    "Adds QR intake, Received files and remote printing"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PrintDefaultsEditor(
    defaults: PrintDefaults,
    enabled: Boolean,
    onChange: ((PrintDefaults) -> PrintDefaults) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Copies",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { onChange { it.copy(copies = it.copies - 1) } },
                enabled = enabled && defaults.copies > 1,
            ) { Text("-") }
            Text(
                text = defaults.copies.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            OutlinedButton(
                onClick = { onChange { it.copy(copies = it.copies + 1) } },
                enabled = enabled && defaults.copies < PrintDefaults.MAX_COPIES,
            ) { Text("+") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = defaults.color,
                onClick = { onChange { it.copy(color = true) } },
                enabled = enabled,
                label = { Text("Colour") },
            )
            FilterChip(
                selected = !defaults.color,
                onClick = { onChange { it.copy(color = false) } },
                enabled = enabled,
                label = { Text("B&W") },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !defaults.duplex,
                onClick = { onChange { it.copy(duplex = false) } },
                enabled = enabled,
                label = { Text("Single-sided") },
            )
            FilterChip(
                selected = defaults.duplex,
                onClick = { onChange { it.copy(duplex = true) } },
                enabled = enabled,
                label = { Text("Duplex") },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "DPI",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            PrintDefaults.DPI_OPTIONS.forEach { dpi ->
                FilterChip(
                    selected = defaults.dpi == dpi,
                    onClick = { onChange { it.copy(dpi = dpi) } },
                    enabled = enabled,
                    label = { Text(dpi.toString()) },
                )
            }
        }
    }
}

private fun modeShortLabel(mode: ConnectionMode): String = when (mode) {
    ConnectionMode.OFFLINE -> "Offline (LAN)"
    ConnectionMode.ONLINE -> "Online (relay + LAN)"
}
