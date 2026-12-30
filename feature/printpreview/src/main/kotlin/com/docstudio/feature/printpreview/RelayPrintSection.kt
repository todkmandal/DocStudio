package com.docstudio.feature.printpreview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docstudio.core.agent.RelayAddress
import com.docstudio.core.agent.RelayJob
import com.docstudio.core.agent.RelayJobStatus
import com.docstudio.core.agent.RelayProtocol

/**
 * Optional Phase 4 print transport: uploads the PDF to the DocStudio cloud
 * relay so a shop PC paired with the shop's QR intake link can print it even
 * when the phone is on another network. LAN printing and Android's system
 * print stay available without any relay.
 */
@Composable
fun RelayPrintSection(
    relay: RelayUiState,
    dpi: Int,
    paperSummary: String,
    isPreparingPdf: Boolean,
    viewModel: PrintPreviewViewModel,
    modifier: Modifier = Modifier,
) {
    var linkText by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var shopId by remember { mutableStateOf("") }
    var intakeCode by remember { mutableStateOf("") }

    ElevatedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Cloud relay (QR intake)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Send the PDF to the shop through the DocStudio relay — works from any network.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!relay.isPaired) {
                OutlinedTextField(
                    value = linkText,
                    onValueChange = { value ->
                        linkText = value
                        RelayAddress.parseIntakeLink(value)?.let { parsed ->
                            baseUrl = parsed.baseUrl
                            shopId = parsed.shopId
                            intakeCode = parsed.intakeCode
                        }
                    },
                    label = { Text("Paste shop intake link (optional)") },
                    placeholder = { Text("https://relay.example.com/i/…?c=…") },
                    singleLine = true,
                    enabled = !relay.isChecking,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Relay URL") },
                    placeholder = { Text("https://relay.example.com") },
                    singleLine = true,
                    enabled = !relay.isChecking,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = shopId,
                        onValueChange = { shopId = it },
                        label = { Text("Shop ID") },
                        singleLine = true,
                        enabled = !relay.isChecking,
                        modifier = Modifier.weight(0.56f),
                    )
                    OutlinedTextField(
                        value = intakeCode,
                        onValueChange = { intakeCode = it.uppercase() },
                        label = { Text("Intake code") },
                        singleLine = true,
                        enabled = !relay.isChecking,
                        modifier = Modifier.weight(0.44f),
                    )
                }
                Button(
                    onClick = { viewModel.pairRelay(baseUrl, shopId, intakeCode) },
                    enabled = baseUrl.isNotBlank() && shopId.isNotBlank() && intakeCode.isNotBlank() && !relay.isChecking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (relay.isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Checking relay…")
                    } else {
                        Text("Pair relay shop")
                    }
                }
                Text(
                    text = "The link is printed on the shop's QR poster or relay setup sheet and contains the shop ID and intake code. Pasting it fills the fields above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                RelayPairedContent(
                    relay = relay,
                    dpi = dpi,
                    paperSummary = paperSummary,
                    isPreparingPdf = isPreparingPdf,
                    onRefresh = viewModel::refreshRelay,
                    onForget = viewModel::unpairRelay,
                    onSetCopies = viewModel::setRelayCopies,
                    onSetDuplex = viewModel::setRelayDuplex,
                    onSetColor = viewModel::setRelayColor,
                    onPrint = viewModel::printViaRelay,
                    onCancelJob = viewModel::cancelRelayJob,
                    onDismissJob = viewModel::dismissRelayJob,
                )
            }

            relay.error?.let { message -> RelayFeedback(message = message, isError = true) }
            relay.notice?.let { message -> RelayFeedback(message = message, isError = false) }
        }
    }
}

@Composable
private fun RelayPairedContent(
    relay: RelayUiState,
    dpi: Int,
    paperSummary: String,
    isPreparingPdf: Boolean,
    onRefresh: () -> Unit,
    onForget: () -> Unit,
    onSetCopies: (Int) -> Unit,
    onSetDuplex: (Boolean) -> Unit,
    onSetColor: (Boolean) -> Unit,
    onPrint: () -> Unit,
    onCancelJob: () -> Unit,
    onDismissJob: () -> Unit,
) {
    val settings = relay.settings
    val host = settings.baseUrl.substringAfter("://").ifBlank { settings.baseUrl }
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
                        imageVector = Icons.Rounded.Cloud,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = settings.shopName.ifBlank { "Relay shop" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$host · shop ${settings.shopId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val status = when {
                        relay.isChecking -> "Checking relay…"
                        relay.reachable && relay.relayVersion.isNotBlank() -> "Connected · relay ${relay.relayVersion}"
                        relay.reachable -> "Connected"
                        else -> "Not checked yet"
                    }
                    val statusColor: Color = when {
                        relay.reachable && !relay.isChecking -> MaterialTheme.colorScheme.primary
                        relay.isChecking -> MaterialTheme.colorScheme.onSurfaceVariant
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
            Text(
                text = "PDFs are deleted from the relay right after printing (at most ${retentionText(relay.retentionHours)}). Upload limit ${formatLimitBytes(relay.maxUploadBytes)}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !relay.isChecking && !relay.isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (relay.isChecking) "Checking…" else "Check relay")
                }
                TextButton(
                    onClick = onForget,
                    enabled = !relay.isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Forget shop")
                }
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
            onClick = { onSetCopies(relay.copies - 1) },
            enabled = relay.copies > 1 && !relay.isSubmitting,
        ) {
            Icon(Icons.Rounded.Remove, contentDescription = "Fewer copies")
        }
        Text(
            text = "${relay.copies}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 30.dp),
        )
        IconButton(
            onClick = { onSetCopies(relay.copies + 1) },
            enabled = relay.copies < RelayProtocol.MAX_COPIES && !relay.isSubmitting,
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "More copies")
        }
    }

    RelaySwitchRow(
        title = "Double-sided (duplex)",
        subtitle = "Only if the shop printer supports duplex.",
        checked = relay.duplex,
        enabled = !relay.isSubmitting,
        onCheckedChange = onSetDuplex,
    )
    RelaySwitchRow(
        title = "Colour",
        subtitle = "Turn off for black & white printing.",
        checked = relay.color,
        enabled = !relay.isSubmitting,
        onCheckedChange = onSetColor,
    )

    Button(
        onClick = onPrint,
        enabled = relay.canPrint && !isPreparingPdf,
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        if (relay.isSubmitting || isPreparingPdf) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(8.dp))
            Text(if (relay.isSubmitting) "Uploading to relay…" else "Preparing PDF…")
        } else {
            Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Print via relay")
        }
    }
    Text(
        text = "The PDF is rendered at $dpi DPI and uploaded over HTTPS to the relay, then printed by the shop PC. You can keep using the app while it prints — reopen this screen to see the result.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    relay.activeJob?.let { job ->
        RelayJobCard(
            job = job,
            busy = relay.isSubmitting,
            onCancel = onCancelJob,
            onDismiss = onDismissJob,
        )
    }
}

@Composable
private fun RelaySwitchRow(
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
private fun RelayJobCard(
    job: RelayJob,
    busy: Boolean,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val container = when (job.status) {
        RelayJobStatus.DONE -> MaterialTheme.colorScheme.secondaryContainer
        RelayJobStatus.FAILED, RelayJobStatus.CANCELLED, RelayJobStatus.EXPIRED ->
            MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }
    val content = when (job.status) {
        RelayJobStatus.DONE -> MaterialTheme.colorScheme.onSecondaryContainer
        RelayJobStatus.FAILED, RelayJobStatus.CANCELLED, RelayJobStatus.EXPIRED ->
            MaterialTheme.colorScheme.onErrorContainer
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
                    text = "${job.statusLabel} · $copiesText",
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                )
                if (job.status != RelayJobStatus.DONE && job.error.isNotBlank()) {
                    Text(
                        text = job.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = content,
                    )
                }
            }
            if (job.canCancel && !busy) {
                TextButton(onClick = onCancel) {
                    Text("Cancel", color = content)
                }
            } else if (job.isTerminal) {
                TextButton(onClick = onDismiss) {
                    Text("Dismiss", color = content)
                }
            }
        }
    }
}

@Composable
private fun RelayFeedback(message: String, isError: Boolean) {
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

private fun retentionText(hours: Double): String {
    if (hours <= 0) return "24 hours"
    return if (hours == hours.toLong().toDouble()) "${hours.toLong()} hours" else "$hours hours"
}
