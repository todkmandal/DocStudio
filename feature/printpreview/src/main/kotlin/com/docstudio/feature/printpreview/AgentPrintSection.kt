package com.docstudio.feature.printpreview

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docstudio.core.agent.AgentJob
import com.docstudio.core.agent.AgentJobStatus
import com.docstudio.core.agent.AgentProtocol
import com.docstudio.core.agent.DiscoveredAgent

/**
 * Print transport that sends the PDF over the local network to the DocStudio PC
 * agent, which prints on a wired USB or shared printer. Optional: Android's
 * system print dialog stays available for Wi-Fi/IPP/Bluetooth printers.
 */
@Composable
fun AgentPrintSection(
    agent: AgentUiState,
    dpi: Int,
    paperSummary: String,
    isPreparingPdf: Boolean,
    viewModel: PrintPreviewViewModel,
    modifier: Modifier = Modifier,
) {
    var showManual by remember { mutableStateOf(false) }
    var manualAddress by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(AgentProtocol.DEFAULT_PORT.toString()) }
    var manualToken by remember { mutableStateOf("") }
    var tokenAgent by remember { mutableStateOf<DiscoveredAgent?>(null) }
    var tokenInput by remember { mutableStateOf("") }

    // Load PC agent software details (version, auto-start state) once connected.
    LaunchedEffect(agent.isPaired, agent.connected) {
        if (agent.isPaired && agent.connected) viewModel.loadSoftware()
    }

    // Android 17+ (API 37) requires the runtime ACCESS_LOCAL_NETWORK permission
    // before the app may reach the PC agent over Wi-Fi. Older versions allow it
    // with the normal INTERNET permission.
    val context = LocalContext.current
    var localNetworkDenied by remember { mutableStateOf(false) }
    var pendingLocalNetworkAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val localNetworkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingLocalNetworkAction
        pendingLocalNetworkAction = null
        if (granted) {
            localNetworkDenied = false
            action?.invoke()
        } else {
            localNetworkDenied = true
        }
    }
    val withLocalNetwork: (() -> Unit) -> Unit = { action ->
        if (Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingLocalNetworkAction = action
            localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            localNetworkDenied = false
            action()
        }
    }

    ElevatedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Shop PC agent",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Print on a wired USB or shared printer through the PC on your Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!agent.isPaired) {
                UnpairedAgentContent(
                    agent = agent,
                    showManual = showManual,
                    onToggleManual = { showManual = !showManual },
                    manualAddress = manualAddress,
                    onManualAddress = { manualAddress = it },
                    manualPort = manualPort,
                    onManualPort = { manualPort = it },
                    manualToken = manualToken,
                    onManualToken = { manualToken = it },
                    onDiscover = { withLocalNetwork { viewModel.discoverAgents() } },
                    onPairManual = { withLocalNetwork { viewModel.pairAgent(manualAddress, manualPort, manualToken) } },
                    onConnectDiscovered = { found ->
                        tokenInput = ""
                        tokenAgent = found
                    },
                )
            } else {
                PairedAgentContent(
                    agent = agent,
                    dpi = dpi,
                    paperSummary = paperSummary,
                    isPreparingPdf = isPreparingPdf,
                    onRefresh = { withLocalNetwork { viewModel.refreshAgent() } },
                    onForget = viewModel::unpairAgent,
                    onSelectPrinter = viewModel::selectPrinter,
                    onSaveDefaultPrinter = { viewModel.saveDefaultPrinter() },
                    onSetCopies = viewModel::setCopies,
                    onSetDuplex = viewModel::setDuplex,
                    onSetColor = viewModel::setColor,
                    onPrint = { withLocalNetwork { viewModel.printViaAgent() } },
                    onDismissJob = viewModel::dismissAgentJob,
                    onReloadSoftware = { withLocalNetwork { viewModel.loadSoftware(force = true) } },
                    onInstallSoftware = { withLocalNetwork { viewModel.installAgentSoftware() } },
                    onShareSoftware = { withLocalNetwork { viewModel.shareAgentSoftware() } },
                    onSaveSoftware = { withLocalNetwork { viewModel.saveAgentSoftwareToDownloads() } },
                )
            }

            if (localNetworkDenied) {
                AgentFeedback(
                    message = "Allow local network access (Nearby devices) for DocStudio in Android Settings to find and print via the PC agent on Wi-Fi.",
                    isError = true,
                )
            }
            agent.error?.let { message -> AgentFeedback(message = message, isError = true) }
            agent.notice?.let { message -> AgentFeedback(message = message, isError = false) }
        }
    }

    val pending = tokenAgent
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { if (!agent.isConnecting) tokenAgent = null },
            title = { Text("Enter pairing token") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${pending.name} · ${pending.displayAddress}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "The pairing token is shown in the PC agent window when it starts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Pairing token") },
                        singleLine = true,
                        enabled = !agent.isConnecting,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = pending
                        tokenAgent = null
                        withLocalNetwork {
                            viewModel.pairAgent(target.host, target.port.toString(), tokenInput, target.name)
                        }
                    },
                    enabled = (tokenInput.isNotBlank() || !pending.authRequired) && !agent.isConnecting,
                ) { Text("Pair") }
            },
            dismissButton = {
                TextButton(
                    onClick = { tokenAgent = null },
                    enabled = !agent.isConnecting,
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun UnpairedAgentContent(
    agent: AgentUiState,
    showManual: Boolean,
    onToggleManual: () -> Unit,
    manualAddress: String,
    onManualAddress: (String) -> Unit,
    manualPort: String,
    onManualPort: (String) -> Unit,
    manualToken: String,
    onManualToken: (String) -> Unit,
    onDiscover: () -> Unit,
    onPairManual: () -> Unit,
    onConnectDiscovered: (DiscoveredAgent) -> Unit,
) {
    Button(
        onClick = onDiscover,
        enabled = !agent.isDiscovering && !agent.isConnecting,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        if (agent.isDiscovering) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(8.dp))
            Text("Searching Wi-Fi…")
        } else {
            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Find PC agents on Wi-Fi")
        }
    }

    agent.discovered.forEach { found ->
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Router,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = found.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val version = if (found.version.isNotBlank()) " · v${found.version}" else ""
                    Text(
                        text = "${found.platformLabel} · ${found.displayAddress}$version",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (found.printers.isNotEmpty()) {
                        Text(
                            text = found.printers.joinToString(", "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onConnectDiscovered(found) },
                    enabled = !agent.isConnecting && found.isCompatible,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    if (agent.isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(if (found.isCompatible) "Connect" else "Update agent")
                    }
                }
            }
        }
    }

    OutlinedButton(
        onClick = onToggleManual,
        enabled = !agent.isConnecting,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(if (showManual) "Hide manual entry" else "Enter PC address manually")
    }

    if (showManual) {
        OutlinedTextField(
            value = manualAddress,
            onValueChange = onManualAddress,
            label = { Text("PC address") },
            placeholder = { Text("192.168.1.5") },
            singleLine = true,
            enabled = !agent.isConnecting,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manualPort,
                onValueChange = onManualPort,
                label = { Text("Port") },
                singleLine = true,
                enabled = !agent.isConnecting,
                modifier = Modifier.weight(0.38f),
            )
            OutlinedTextField(
                value = manualToken,
                onValueChange = onManualToken,
                label = { Text("Pairing token") },
                singleLine = true,
                enabled = !agent.isConnecting,
                modifier = Modifier.weight(0.62f),
            )
        }
        Button(
            onClick = onPairManual,
            enabled = manualAddress.isNotBlank() && !agent.isConnecting,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            if (agent.isConnecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Connecting…")
            } else {
                Text("Pair & connect")
            }
        }
    }

    Text(
        text = "Start docstudio-agent on the shop PC and keep the phone on the same Wi-Fi or hotspot. The token is printed in the agent window.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PairedAgentContent(
    agent: AgentUiState,
    dpi: Int,
    paperSummary: String,
    isPreparingPdf: Boolean,
    onRefresh: () -> Unit,
    onForget: () -> Unit,
    onSelectPrinter: (String) -> Unit,
    onSaveDefaultPrinter: () -> Unit,
    onSetCopies: (Int) -> Unit,
    onSetDuplex: (Boolean) -> Unit,
    onSetColor: (Boolean) -> Unit,
    onPrint: () -> Unit,
    onDismissJob: () -> Unit,
    onReloadSoftware: () -> Unit,
    onInstallSoftware: () -> Unit,
    onShareSoftware: () -> Unit,
    onSaveSoftware: () -> Unit,
) {
    AgentStatusCard(agent = agent, onRefresh = onRefresh, onForget = onForget)

    if (agent.connected) {
        if (agent.printers.isNotEmpty()) {
            Text(
                text = "Printer",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                agent.printers.forEach { printer ->
                    val selected = printer.name == agent.selectedPrinter
                    val borderColor = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(12.dp))
                            .clickable(enabled = !agent.isSubmitting) { onSelectPrinter(printer.name) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                enabled = !agent.isSubmitting,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = printer.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = buildList {
                                    if (printer.name == agent.savedPrinter) add("Shop default")
                                    else if (printer.isDefault) add("PC default")
                                    if (printer.statusLabel.isNotBlank()) add(printer.statusLabel)
                                    if (printer.port.isNotBlank()) add(printer.port)
                                }.joinToString(" · ")
                                if (meta.isNotBlank()) {
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Text(
                text = "No printers found on the PC. Install the printer driver on the PC, then check the connection again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (agent.selectedPrinter.isNotBlank()) {
            if (agent.isSelectedSavedDefault) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Shop default — app, QR page and inbox jobs print here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onSaveDefaultPrinter,
                    enabled = !agent.isSavingPrinter && !agent.isSubmitting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (agent.isSavingPrinter) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (agent.isSavingPrinter) "Saving default printer…"
                        else "Set \"${agent.selectedPrinter}\" as shop default",
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Copies", style = MaterialTheme.typography.bodyMedium)
                if (paperSummary.isNotBlank()) {
                    Text(
                        text = "Paper: $paperSummary",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = { onSetCopies(agent.copies - 1) },
                enabled = agent.copies > 1 && !agent.isSubmitting,
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = "Fewer copies")
            }
            Text(
                text = "${agent.copies}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 30.dp),
            )
            IconButton(
                onClick = { onSetCopies(agent.copies + 1) },
                enabled = agent.copies < AgentProtocol.MAX_COPIES && !agent.isSubmitting,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "More copies")
            }
        }

        OptionSwitchRow(
            title = "Double-sided (duplex)",
            subtitle = "Only if the printer supports duplex.",
            checked = agent.duplex,
            enabled = !agent.isSubmitting,
            onCheckedChange = onSetDuplex,
        )
        OptionSwitchRow(
            title = "Colour",
            subtitle = "Turn off for black & white printing.",
            checked = agent.color,
            enabled = !agent.isSubmitting,
            onCheckedChange = onSetColor,
        )

        Button(
            onClick = onPrint,
            enabled = agent.canPrint && !isPreparingPdf,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (agent.isSubmitting || isPreparingPdf) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (agent.isSubmitting) "Sending to PC…" else "Preparing PDF…")
            } else {
                Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Print via PC agent")
            }
        }
        agent.selectedPrinterStatus.takeIf { it.isNotBlank() && it != "Ready" }?.let { status ->
            Text(
                text = "Printer status on PC: $status",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            text = "The PDF is rendered at $dpi DPI and sent to the PC over your local Wi-Fi. Keep the agent window open until the job shows Printed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        AgentSoftwareCard(
            agent = agent,
            onReload = onReloadSoftware,
            onInstall = onInstallSoftware,
            onShare = onShareSoftware,
            onSave = onSaveSoftware,
        )
    }

    agent.activeJob?.let { job -> AgentJobCard(job = job, onDismiss = onDismissJob) }
}

@Composable
private fun AgentSoftwareCard(
    agent: AgentUiState,
    onReload: () -> Unit,
    onInstall: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    val software = agent.software
    val busy = agent.isSoftwareBusy
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "PC agent software",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val details = when {
                        software == null -> "Checking the agent installed on this PC…"
                        else -> buildString {
                            append(software.name.ifBlank { "DocStudio PC Agent" })
                            if (software.version.isNotBlank()) append(" v${software.version}")
                            if (software.available && software.sizeBytes > 0) {
                                append(" · ${formatLimitBytes(software.sizeBytes)}")
                            }
                            append(if (software.autostart) " · auto-start ON" else " · auto-start OFF")
                        }
                    }
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = onReload) {
                        Icon(Icons.Rounded.Router, contentDescription = "Refresh PC agent details")
                    }
                }
            }
            Text(
                text = "Install / repair sets the agent to start automatically when this PC logs in and saves the selected printer as the shop default. Share or save the agent app to set up another PC.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onInstall,
                enabled = !busy && !agent.isSubmitting,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (software?.autostart == true) "Repair / re-install auto-start on this PC" else "Install / enable auto-start on this PC")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onShare,
                    enabled = !busy &&
                        !agent.isSubmitting &&
                        software?.available != false,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share agent app", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onSave,
                    enabled = !busy &&
                        !agent.isSubmitting &&
                        software?.available != false,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save to Downloads", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (software?.available == false) {
                Text(
                    text = "This agent build cannot share its executable. Download the PC agent from the release page instead.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun AgentStatusCard(
    agent: AgentUiState,
    onRefresh: () -> Unit,
    onForget: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Computer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    val title = agent.ping?.name?.takeIf { it.isNotBlank() }
                        ?: agent.settings.agentName.ifBlank { "Shop PC" }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val platform = agent.ping?.platformLabel
                    Text(
                        text = agent.settings.endpointAddress + if (!platform.isNullOrBlank()) " · $platform" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val status = when {
                        agent.isConnecting -> "Checking connection…"
                        agent.connected -> {
                            val version = agent.ping?.version?.takeIf { it.isNotBlank() }
                            if (version != null) "Connected · agent $version" else "Connected"
                        }
                        else -> "Offline"
                    }
                    val statusColor: Color = when {
                        agent.connected -> MaterialTheme.colorScheme.primary
                        agent.isConnecting -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.error
                    }
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !agent.isConnecting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (agent.isConnecting) "Checking…" else "Check connection")
                }
                TextButton(
                    onClick = onForget,
                    enabled = !agent.isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Forget PC")
                }
            }
        }
    }
}

@Composable
private fun OptionSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun AgentJobCard(job: AgentJob, onDismiss: () -> Unit) {
    val container = when (job.status) {
        AgentJobStatus.DONE -> MaterialTheme.colorScheme.secondaryContainer
        AgentJobStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }
    val content = when (job.status) {
        AgentJobStatus.DONE -> MaterialTheme.colorScheme.onSecondaryContainer
        AgentJobStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = container,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (job.isActive) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = job.title.ifBlank { "Print job" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val copiesText = if (job.copies == 1) "1 copy" else "${job.copies} copies"
                Text(
                    text = "${job.statusLabel} · ${job.printer.ifBlank { "PC printer" }} · $copiesText",
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                )
                if (job.status == AgentJobStatus.FAILED && job.error.isNotBlank()) {
                    Text(
                        text = job.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = content,
                    )
                }
            }
            TextButton(onClick = onDismiss) {
                Text("Dismiss", color = content)
            }
        }
    }
}

@Composable
private fun AgentFeedback(message: String, isError: Boolean) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
