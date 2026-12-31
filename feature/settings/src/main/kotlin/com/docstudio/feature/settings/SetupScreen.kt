package com.docstudio.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.PrintDefaults
import java.io.File

/**
 * One-time full-system setup (also reopenable from Settings):
 * shop details → offline/online mode & relay → PC agent & default printer →
 * print defaults. Every step is persisted as soon as it is confirmed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    onDone: () -> Unit,
    onSkip: () -> Unit = onDone,
    modifier: Modifier = Modifier,
    viewModel: SetupViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(state.finished) {
        if (state.finished) onDone()
    }

    val context = LocalContext.current
    LaunchedEffect(state.shareRequest) {
        val path = state.shareFilePath
        if (state.shareRequest > 0 && path != null) {
            try {
                val file = File(path)
                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "DocStudio PC Agent — shop PC par chalao, phir app me pairing token daalo.")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "Share PC agent"))
            } catch (_: Exception) {
                // Share sheet khulne me dikkat ho to notice text neeche dikhta rahega.
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (state.step != SetupStep.SHOP) {
                        IconButton(onClick = viewModel::back) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                title = {
                    Column {
                        Text("Shop setup", fontWeight = FontWeight.SemiBold)
                        if (!state.isLoading) {
                            Text(
                                text = "Step ${state.stepNumber} of 4",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (!state.isLoading && !state.finished) {
                        TextButton(onClick = onSkip) { Text("Later") }
                    }
                },
            )
        },
    ) { innerPadding ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                LinearProgressIndicator(
                    progress = { state.stepNumber / 4f },
                    modifier = Modifier.fillMaxWidth(),
                )
                when (state.step) {
                    SetupStep.SHOP -> ShopStep(state, viewModel)
                    SetupStep.CONNECTION -> ConnectionStep(state, viewModel)
                    SetupStep.AGENT -> AgentStep(state, viewModel)
                    SetupStep.DEFAULTS -> DefaultsStep(state, viewModel)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun StepHeader(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ShopStep(state: SetupUiState, viewModel: SetupViewModel) {
    StepHeader(
        title = "Your shop details",
        description = "Saved only on this device. Used on receipts, QR posters and print headers.",
    )
    OutlinedTextField(
        value = state.shopName,
        onValueChange = viewModel::onShopNameChange,
        label = { Text("Shop name *") },
        placeholder = { Text("e.g. Sharma Digital Seva") },
        singleLine = true,
        enabled = !state.savingShop,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.ownerName,
        onValueChange = viewModel::onOwnerNameChange,
        label = { Text("Owner name (optional)") },
        singleLine = true,
        enabled = !state.savingShop,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.phone,
        onValueChange = viewModel::onPhoneChange,
        label = { Text("Phone (optional)") },
        singleLine = true,
        enabled = !state.savingShop,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.address,
        onValueChange = viewModel::onAddressChange,
        label = { Text("Address (optional)") },
        enabled = !state.savingShop,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.footerNote,
        onValueChange = viewModel::onFooterNoteChange,
        label = { Text("Receipt footer note (optional)") },
        enabled = !state.savingShop,
        modifier = Modifier.fillMaxWidth(),
    )
    state.shopError?.let { ErrorText(it) }
    Button(
        onClick = viewModel::submitShop,
        enabled = !state.savingShop && state.shopNameValid,
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        if (state.savingShop) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp))
        }
        Text("Save & continue")
    }
}

@Composable
private fun ConnectionStep(state: SetupUiState, viewModel: SetupViewModel) {
    StepHeader(
        title = "How should the shop work?",
        description = "Both options keep your files private. You can change this later in Settings.",
    )
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModeOptionCard(
            title = "Offline (LAN only)",
            description = "PC agent over shop Wi-Fi/hotspot + Android system print. No internet needed — best for daily counter printing.",
            icon = { Icon(Icons.Rounded.Wifi, contentDescription = null) },
            selected = state.connectionMode == ConnectionMode.OFFLINE,
            onClick = { viewModel.setConnectionMode(ConnectionMode.OFFLINE) },
        )
        ModeOptionCard(
            title = "Online (Cloud relay + LAN)",
            description = "Adds the Cloudflare relay: customers upload from the QR page, Received files appear on Home, and printing works from any network.",
            icon = { Icon(Icons.Rounded.Cloud, contentDescription = null) },
            selected = state.connectionMode == ConnectionMode.ONLINE,
            onClick = { viewModel.setConnectionMode(ConnectionMode.ONLINE) },
        )
    }

    if (state.connectionMode == ConnectionMode.ONLINE) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Cloud relay pairing",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Paste the shop intake link from your relay setup sheet or QR poster, or enter the three values. You can also add this later.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = state.relayLink,
                    onValueChange = viewModel::onRelayLinkChange,
                    label = { Text("Paste intake link (optional)") },
                    placeholder = { Text("https://relay.example.com/i/…?c=…") },
                    singleLine = true,
                    enabled = !state.relayBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.relayUrl,
                    onValueChange = viewModel::onRelayUrlChange,
                    label = { Text("Relay URL") },
                    placeholder = { Text("https://relay.example.com") },
                    singleLine = true,
                    enabled = !state.relayBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.relayShopId,
                        onValueChange = viewModel::onRelayShopIdChange,
                        label = { Text("Shop ID") },
                        singleLine = true,
                        enabled = !state.relayBusy,
                        modifier = Modifier.weight(0.56f),
                    )
                    OutlinedTextField(
                        value = state.relayIntakeCode,
                        onValueChange = viewModel::onRelayIntakeCodeChange,
                        label = { Text("Intake code") },
                        singleLine = true,
                        enabled = !state.relayBusy,
                        modifier = Modifier.weight(0.44f),
                    )
                }
                if (state.relayPaired) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = state.relayNotice ?: "Relay paired.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = viewModel::verifyRelay,
                        enabled = state.relayFieldsStarted && !state.relayBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (state.relayBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Checking relay…")
                        } else {
                            Text("Verify & save relay pairing")
                        }
                    }
                    state.relayNotice?.let { NoticeText(it) }
                }
                state.relayError?.let { ErrorText(it) }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Offline mode: printing works over the shop's local Wi-Fi/hotspot through the PC agent and Android print. QR intake and Received files are hidden until you switch to Online.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(14.dp),
            )
        }
    }

    state.connectionError?.let { ErrorText(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = viewModel::back,
            modifier = Modifier
                .weight(1f)
                .height(50.dp),
        ) { Text("Back") }
        Button(
            onClick = viewModel::submitConnection,
            enabled = state.canContinueConnection,
            modifier = Modifier
                .weight(1.6f)
                .height(50.dp),
        ) { Text("Continue to PC agent") }
    }
    if (!state.canContinueConnection) {
        Text(
            text = "Finish relay pairing, or clear the relay fields to continue without it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun ModeOptionCard(
    title: String,
    description: String,
    icon: @Composable () -> Unit,
    selected: Boolean,
    onClick: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    icon()
                    Spacer(Modifier.width(6.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AgentStep(state: SetupUiState, viewModel: SetupViewModel) {
    val qrPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) viewModel.onPairingQrImage(uri)
    }
    var pairingCode by remember { mutableStateOf("") }
    StepHeader(
        title = "Shop PC agent",
        description = "Pair with the DocStudio agent on the shop computer for wired USB or shared printers, Office→PDF conversion and Received files.",
    )

    if (state.agentConnected) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.agentName.ifBlank { "PC agent" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Connected at ${state.agentHost}:${state.agentPort}" +
                            state.agentVersion.takeIf { it.isNotBlank() }?.let { " · v$it" }.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Text("Default printer", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (state.printers.isEmpty()) {
            NoticeText("The PC did not report any printers. Install the printer driver on the PC, then reconnect.")
        } else {
            Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.printers.forEach { printer ->
                    val selected = state.selectedPrinter == printer.name
                    OutlinedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { viewModel.selectPrinter(printer.name) },
                            ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(printer.name, style = MaterialTheme.typography.bodyLarge)
                                val details = listOfNotNull(
                                    printer.statusLabel.takeIf { it.isNotBlank() },
                                    "PC default".takeIf { printer.isDefault },
                                    "Shop default".takeIf { state.savedPrinter == printer.name },
                                ).joinToString(" · ")
                                if (details.isNotBlank()) {
                                    Text(
                                        text = details,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("PC agent software", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                val software = state.software
                Text(
                    text = buildString {
                        append("Version ").append(software?.version?.ifBlank { "unknown" } ?: state.agentVersion.ifBlank { "unknown" })
                        append(" · ").append(if (software?.autostart == true) "auto-start enabled" else "auto-start not enabled yet")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Enable auto-start so the agent opens automatically when the shop PC logs in, and save the selected printer as the shop default for app, QR intake and USB inbox jobs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = viewModel::installAgentSoftware,
                    enabled = !state.installBusy && (state.selectedPrinter.isNotBlank() || state.printers.isEmpty()),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (state.installBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Installing…")
                    } else {
                        Text(
                            if (state.selectedPrinter.isNotBlank()) {
                                "Enable auto-start & save \"${state.selectedPrinter}\""
                            } else {
                                "Enable auto-start on this PC"
                            },
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = viewModel::downloadAgentSoftware,
                        enabled = state.agentConnected && !state.softwareBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Download agent")
                    }
                    OutlinedButton(
                        onClick = viewModel::shareAgentSoftware,
                        enabled = state.agentConnected && !state.softwareBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Share agent")
                    }
                }
                Text(
                    text = "Download/Share se wahi PC agent file milegi jo is samay shop PC par chal rahi hai (Downloads/DocStudio me save hoti hai).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.softwareBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Agent file mil rahi hai…")
                    }
                }
                state.softwareNotice?.let { NoticeText(it) }
                state.softwareError?.let { ErrorText(it) }
                state.installNotice?.let { NoticeText(it) }
                state.installError?.let { ErrorText(it) }
            }
        }
    } else {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Find the PC agent on this Wi-Fi",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedButton(
                    onClick = viewModel::searchAgents,
                    enabled = !state.discovering && !state.agentConnecting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.discovering) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Searching…")
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Search PC agents")
                    }
                }
                state.discovered.forEach { found ->
                    OutlinedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.pickDiscovered(found) },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(found.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    text = "${found.displayAddress} · ${found.platformLabel}" +
                                        found.version.takeIf { it.isNotBlank() }?.let { " · v$it" }.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!found.isCompatible) {
                                Text("Update needed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                state.discoverNotice?.let { NoticeText(it) }
            }
        }

        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "QR se connect karo (sabse easy)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "PC par agent chalao → browser me http://<PC-IP>:47820/editor kholo → Token daal kar \"Mobile pairing QR\" dikhao → us QR ki photo lekar yaha upload karo, ya neeche code paste karo. Camera permission nahi chahiye.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = { pairingCode = it },
                    label = { Text("Pairing code paste karo") },
                    placeholder = { Text("docstudio-agent://pair?host=…&token=…") },
                    singleLine = false,
                    minLines = 1,
                    maxLines = 3,
                    enabled = !state.agentConnecting,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { viewModel.connectFromPairingCode(pairingCode) },
                        enabled = !state.agentConnecting && pairingCode.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Code se connect")
                    }
                    OutlinedButton(
                        onClick = { qrPicker.launch("image/*") },
                        enabled = !state.agentConnecting,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("QR photo choose karo")
                    }
                }
                Text(
                    text = "Or connect manually",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Enter the address, port and pairing token shown on the PC agent window.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.agentHost,
                        onValueChange = viewModel::onAgentHostChange,
                        label = { Text("PC address") },
                        placeholder = { Text("192.168.1.5") },
                        singleLine = true,
                        enabled = !state.agentConnecting,
                        modifier = Modifier.weight(1.6f),
                    )
                    OutlinedTextField(
                        value = state.agentPort,
                        onValueChange = viewModel::onAgentPortChange,
                        label = { Text("Port") },
                        singleLine = true,
                        enabled = !state.agentConnecting,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.9f),
                    )
                }
                OutlinedTextField(
                    value = state.agentToken,
                    onValueChange = viewModel::onAgentTokenChange,
                    label = { Text("Pairing token") },
                    singleLine = true,
                    enabled = !state.agentConnecting,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = viewModel::connectAgent,
                    enabled = !state.agentConnecting && state.agentHost.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (state.agentConnecting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Connecting…")
                    } else {
                        Text("Connect PC agent")
                    }
                }
                state.agentNotice?.let { NoticeText(it) }
                state.agentError?.let { ErrorText(it) }
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = viewModel::back,
            enabled = !state.agentConnecting && !state.installBusy,
            modifier = Modifier
                .weight(1f)
                .height(50.dp),
        ) { Text("Back") }
        Button(
            onClick = viewModel::goToDefaults,
            enabled = !state.agentConnecting && !state.installBusy,
            modifier = Modifier
                .weight(1.6f)
                .height(50.dp),
        ) {
            Text(if (state.agentConnected) "Continue to defaults" else "Skip PC setup for now")
        }
    }
}

@Composable
private fun DefaultsStep(state: SetupUiState, viewModel: SetupViewModel) {
    StepHeader(
        title = "Print defaults & finish",
        description = "These defaults are applied to new print jobs. You can edit them anytime in Settings.",
    )

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Default copies", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { viewModel.setCopies(state.copies - 1) },
                    enabled = state.copies > 1,
                ) { Text("-") }
                Text(
                    text = state.copies.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
                OutlinedButton(
                    onClick = { viewModel.setCopies(state.copies + 1) },
                    enabled = state.copies < PrintDefaults.MAX_COPIES,
                ) { Text("+") }
            }

            Text("Colour", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = state.color, onClick = { viewModel.setColor(true) }, label = { Text("Colour") })
                FilterChip(selected = !state.color, onClick = { viewModel.setColor(false) }, label = { Text("Black & white") })
            }

            Text("Sides", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !state.duplex, onClick = { viewModel.setDuplex(false) }, label = { Text("Single-sided") })
                FilterChip(selected = state.duplex, onClick = { viewModel.setDuplex(true) }, label = { Text("Duplex") })
            }

            Text("Print quality", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PrintDefaults.DPI_OPTIONS.forEach { dpi ->
                    FilterChip(
                        selected = state.dpi == dpi,
                        onClick = { viewModel.setDpi(dpi) },
                        label = { Text("$dpi") },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                text = "150 = draft · 300 = recommended print quality · 600 = best (slower, larger PDF).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Setup summary", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            SummaryRow("Shop", state.shopName.ifBlank { "Not set" })
            SummaryRow(
                "Mode",
                if (state.connectionMode == ConnectionMode.ONLINE) "Online · Cloud relay + LAN" else "Offline · LAN only",
            )
            SummaryRow(
                "Cloud relay",
                if (state.relayPaired) "Paired · ${state.relayShopName.ifBlank { "shop" }}" else "Not paired (optional)",
            )
            SummaryRow(
                "PC agent",
                if (state.agentConnected) "Connected · ${state.agentName.ifBlank { state.agentHost }}" else "Not connected (optional)",
            )
            SummaryRow(
                "Default printer",
                state.selectedPrinter.ifBlank { state.savedPrinter }.ifBlank { "PC default" },
            )
            SummaryRow(
                "PC auto-start",
                if (state.software?.autostart == true) "Enabled" else "Not enabled yet",
            )
            SummaryRow(
                "Print defaults",
                "${state.copies} cop${if (state.copies == 1) "y" else "ies"} · " +
                    (if (state.color) "Colour" else "B&W") + " · " +
                    (if (state.duplex) "Duplex" else "Single-sided") + " · ${state.dpi} DPI",
            )
        }
    }

    state.finishError?.let { ErrorText(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = viewModel::back,
            enabled = !state.finishBusy,
            modifier = Modifier
                .weight(1f)
                .height(50.dp),
        ) { Text("Back") }
        Button(
            onClick = viewModel::finish,
            enabled = !state.finishBusy,
            modifier = Modifier
                .weight(1.7f)
                .height(50.dp),
        ) {
            if (state.finishBusy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp))
                Text("Saving…")
            } else {
                Text("Finish setup")
            }
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun NoticeText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}
