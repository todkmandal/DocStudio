package com.docstudio.feature.printpreview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.designsystem.components.DocEmptyState
import com.docstudio.core.ads.DocStudioNativeAd
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.model.PageSize
import com.docstudio.core.rendering.ExportDefaults
import com.docstudio.core.rendering.RenderMath
import java.util.Locale

@Composable
fun PrintPreviewScreen(
    projectId: String,
    pageIndex: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PrintPreviewViewModel = hiltViewModel(),
) {
    LaunchedEffect(projectId, pageIndex) { viewModel.load(projectId, pageIndex) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val agent by viewModel.agent.collectAsStateWithLifecycle()
    val relay by viewModel.relay.collectAsStateWithLifecycle()
    val ipp by viewModel.ipp.collectAsStateWithLifecycle()
    val connectionMode by viewModel.connectionMode.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PrintPreviewTopBar(ui = ui, onBack = onBack)
        },
        bottomBar = {
            if (ui.loadState == PrintLoadState.CONTENT) {
                PrintActionBar(ui = ui, agent = agent, viewModel = viewModel)
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (ui.loadState) {
                PrintLoadState.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                PrintLoadState.ERROR -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DocEmptyState(
                        icon = Icons.Rounded.Print,
                        title = "Print preview unavailable",
                        description = ui.loadError ?: "This project could not be opened.",
                        action = { Button(onClick = onBack) { Text("Go back") } },
                    )
                }

                PrintLoadState.CONTENT -> PrintPreviewContent(
                    ui = ui,
                    agent = agent,
                    relay = relay,
                    ipp = ipp,
                    connectionMode = connectionMode,
                    viewModel = viewModel,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrintPreviewTopBar(ui: PrintPreviewUiState, onBack: () -> Unit) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
            }
        },
        title = {
            Column {
                Text("Print preview", fontWeight = FontWeight.SemiBold)
                if (ui.projectName.isNotBlank()) {
                    Text(
                        text = ui.projectName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    )
}

@Composable
private fun PrintActionBar(ui: PrintPreviewUiState, agent: AgentUiState, viewModel: PrintPreviewViewModel) {
    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = viewModel::sharePdf,
                enabled = !ui.isPreparingPdf,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share PDF")
            }
            Button(
                onClick = viewModel::print,
                enabled = !ui.isPreparingPdf,
                modifier = Modifier
                    .weight(1.25f)
                    .height(50.dp),
            ) {
                if (ui.isPreparingPdf) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Preparing…")
                } else {
                    Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    // Disambiguate from "Print via PC agent" when the PC agent is connected.
                    Text(if (agent.connected) "System print" else "Print")
                }
            }
        }
    }
}

@Composable
private fun PrintPreviewContent(
    ui: PrintPreviewUiState,
    agent: AgentUiState,
    relay: RelayUiState,
    ipp: IppUiState,
    connectionMode: ConnectionMode,
    viewModel: PrintPreviewViewModel,
) {
    // The model always has at least one page once loaded.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val selectedIndex = ui.selectedPageIndex.coerceAtLeast(0)
        val pageNumber = (selectedIndex + 1).coerceAtMost(ui.pageCount)
        val paperText = paperSummary(ui, pageNumber)

        // Large page preview, centred like a sheet of paper.
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(vertical = 16.dp, horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val preview = ui.previews.getOrNull(selectedIndex)
                val aspect = pageAspect(ui, selectedIndex)
                if (preview != null && !preview.isRecycled) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.72f)
                            .aspectRatio(aspect)
                            .shadow(6.dp, RoundedCornerShape(2.dp))
                            .background(Color.White),
                    ) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "Preview of page $pageNumber",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.72f)
                            .aspectRatio(aspect)
                            .background(Color.White, RoundedCornerShape(2.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Page $pageNumber of ${ui.pageCount} · $paperText",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (ui.pageCount > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("Pages")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    repeat(ui.pageCount) { index ->
                        val selected = index == selectedIndex
                        val thumb = ui.previews.getOrNull(index)
                        val aspect = pageAspect(ui, index)
                        val borderColor = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(74.dp)
                                .clickable { viewModel.selectPage(index) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspect)
                                    .background(Color.White, RoundedCornerShape(3.dp))
                                    .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(3.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (thumb != null && !thumb.isRecycled) {
                                    Image(
                                        bitmap = thumb.asImageBitmap(),
                                        contentDescription = "Page ${index + 1}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }

        // Paper & output details.
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionTitle("Paper & output")
                DetailRow("Paper", paperText)
                val size = pageSizeAt(ui, selectedIndex)
                if (size != null) {
                    val px = RenderMath.outputSizeFor(size, ui.dpi)
                    DetailRow(
                        label = "Paper size",
                        value = String.format(Locale.US, "%.1f × %.1f mm", ui.pageIndexSizeWidth(selectedIndex), ui.pageIndexSizeHeight(selectedIndex)),
                    )
                    DetailRow(
                        label = "Output",
                        value = "${px.width} × ${px.height} px at ${ui.dpi} DPI",
                    )
                }
                DetailRow("To print", if (ui.pageCount == 1) "1 page" else "${ui.pageCount} pages, all included")
            }
        }

        // DPI selection.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionTitle("Print quality")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ExportDefaults.DPI_OPTIONS.forEach { dpi ->
                    FilterChip(
                        selected = ui.dpi == dpi,
                        onClick = { viewModel.setDpi(dpi) },
                        enabled = !ui.isPreparingPdf,
                        label = { Text("$dpi · ${dpiLabel(dpi)}") },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Hint("Pages are rendered at this DPI with the exact paper size. 300 DPI is recommended for most printers.")
        }

        // The mode chosen in Settings decides which transport is shown first.
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (connectionMode == ConnectionMode.ONLINE) {
                    "Online mode · Cloud relay (QR intake) is shown first, with the shop PC agent for LAN printing and Received files. Change mode in Settings."
                } else {
                    "Offline mode · Shop PC agent over LAN is shown first, with Android system print — no internet needed. Change mode in Settings."
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp),
            )
        }

        if (connectionMode == ConnectionMode.ONLINE) {
            // Optional cloud relay (QR intake) for printing a shop PC from another network.
            RelayPrintSection(
                relay = relay,
                dpi = ui.dpi,
                paperSummary = ui.pageSummaries.firstOrNull().orEmpty(),
                isPreparingPdf = ui.isPreparingPdf,
                viewModel = viewModel,
            )
            // Optional shop PC agent (wired USB / shared printer over local Wi-Fi).
            AgentPrintSection(
                agent = agent,
                dpi = ui.dpi,
                paperSummary = ui.pageSummaries.firstOrNull().orEmpty(),
                isPreparingPdf = ui.isPreparingPdf,
                viewModel = viewModel,
            )
        } else {
            // Optional shop PC agent (wired USB / shared printer over local Wi-Fi).
            AgentPrintSection(
                agent = agent,
                dpi = ui.dpi,
                paperSummary = ui.pageSummaries.firstOrNull().orEmpty(),
                isPreparingPdf = ui.isPreparingPdf,
                viewModel = viewModel,
            )
            // Optional cloud relay (QR intake) for printing a shop PC from another network.
            RelayPrintSection(
                relay = relay,
                dpi = ui.dpi,
                paperSummary = ui.pageSummaries.firstOrNull().orEmpty(),
                isPreparingPdf = ui.isPreparingPdf,
                viewModel = viewModel,
            )
        }

        DirectIppSection(
            ipp = ipp,
            isPreparingPdf = ui.isPreparingPdf,
            onUriChange = viewModel::setIppPrinterUri,
            onCopiesChange = viewModel::setIppCopies,
            onColorChange = viewModel::setIppColor,
            onDuplexChange = viewModel::setIppDuplex,
            onCheck = viewModel::checkIppPrinter,
            onPrint = viewModel::printViaIpp,
        )

        ui.errorMessage?.let { message ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        // Printing tips.
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "For accurate printing",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                TipRow("In the print dialog open Paper size and Scale, then choose 100% (Actual size).")
                TipRow("Wi-Fi, IPP and Bluetooth printers appear automatically from Android's print service.")
                TipRow("Wired USB printers: print from the DocStudio PC agent on your shop computer.")
                TipRow("Every page is placed at its real size, so nothing is stretched or cropped.")
            }
        }

        DocStudioNativeAd(modifier = Modifier.fillMaxWidth())

        Hint("Temporary print files are stored on this device and auto-deleted after 24 hours.")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(92.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TipRow(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = "•",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun DirectIppSection(
    ipp: IppUiState,
    isPreparingPdf: Boolean,
    onUriChange: (String) -> Unit,
    onCopiesChange: (Int) -> Unit,
    onColorChange: (Boolean) -> Unit,
    onDuplexChange: (Boolean) -> Unit,
    onCheck: () -> Unit,
    onPrint: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionTitle("Direct Wi-Fi printer (IPP)")
        Hint("Print directly to a network printer on the same Wi-Fi. Enter the printer's IPP URL (example: ipp://192.168.1.50/ipp/print).")
        OutlinedTextField(
            value = ipp.printerUri,
            onValueChange = onUriChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Printer IPP URL") },
            singleLine = true,
            placeholder = { Text("ipp://192.168.1.50/ipp/print") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Copies: ${ipp.copies}", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onCopiesChange(ipp.copies - 1) }, enabled = ipp.copies > 1) { Text("-") }
            TextButton(onClick = { onCopiesChange(ipp.copies + 1) }, enabled = ipp.copies < 99) { Text("+") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = ipp.color, onClick = { onColorChange(true) }, label = { Text("Color") })
            FilterChip(selected = !ipp.color, onClick = { onColorChange(false) }, label = { Text("B/W") })
            FilterChip(selected = ipp.duplex, onClick = { onDuplexChange(!ipp.duplex) }, label = { Text(if (ipp.duplex) "Duplex" else "Single-sided") })
        }
        ipp.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        ipp.notice?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onCheck,
                enabled = !ipp.isPrinting && !isPreparingPdf && ipp.printerUri.isNotBlank(),
            ) { Text("Check printer") }
            Button(
                onClick = onPrint,
                enabled = !ipp.isPrinting && !isPreparingPdf && ipp.printerUri.isNotBlank(),
            ) {
                if (ipp.isPrinting || isPreparingPdf) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (ipp.isPrinting) "Sending..." else "Print")
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun dpiLabel(dpi: Int): String = when (dpi) {
    150 -> "Draft"
    300 -> "Print"
    600 -> "Best"
    else -> "$dpi"
}

private fun paperSummary(ui: PrintPreviewUiState, pageNumber: Int): String {
    // Paper metadata comes from the page sizes attached to the UI state.
    return ui.pageSummaries.getOrNull(pageNumber - 1) ?: ""
}

private fun pageAspect(ui: PrintPreviewUiState, index: Int): Float =
    ui.pageAspects.getOrNull(index) ?: (210f / 297f)

private fun pageSizeAt(ui: PrintPreviewUiState, index: Int): PageSize? = ui.pageSizes.getOrNull(index)

private fun PrintPreviewUiState.pageIndexSizeWidth(index: Int): Double =
    pageSizes.getOrNull(index)?.widthMm ?: 0.0

private fun PrintPreviewUiState.pageIndexSizeHeight(index: Int): Double =
    pageSizes.getOrNull(index)?.heightMm ?: 0.0
