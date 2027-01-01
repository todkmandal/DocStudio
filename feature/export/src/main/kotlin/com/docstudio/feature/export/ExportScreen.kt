package com.docstudio.feature.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.designsystem.components.DocEmptyState
import com.docstudio.core.model.PageSize
import com.docstudio.core.rendering.ExportedFile
import com.docstudio.core.rendering.ExportDefaults
import com.docstudio.core.rendering.ExportFormat
import com.docstudio.core.rendering.ExportResult
import com.docstudio.core.rendering.RenderMath
import java.util.Locale

@Composable
fun ExportScreen(
    projectId: String,
    pageIndex: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ExportViewModel = hiltViewModel(),
) {
    LaunchedEffect(projectId, pageIndex) { viewModel.load(projectId, pageIndex) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ExportTopBar(ui = ui, onBack = onBack)
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (ui.loadState) {
                ExportLoadState.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                ExportLoadState.ERROR -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DocEmptyState(
                        icon = Icons.Rounded.Share,
                        title = "Export unavailable",
                        description = ui.loadError ?: "This project could not be opened.",
                        action = { Button(onClick = onBack) { Text("Go back") } },
                    )
                }

                ExportLoadState.CONTENT -> ExportContent(
                    ui = ui,
                    viewModel = viewModel,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportTopBar(ui: ExportUiState, onBack: () -> Unit) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
            }
        },
        title = {
            Column {
                Text("Export & share", fontWeight = FontWeight.SemiBold)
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
private fun ExportContent(
    ui: ExportUiState,
    viewModel: ExportViewModel,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // ---------------------------------------------------------- format
        SectionTitle("Format")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ExportFormat.entries.forEach { format ->
                FilterChip(
                    selected = ui.format == format,
                    onClick = { viewModel.setFormat(format) },
                    enabled = !ui.isExporting,
                    label = { Text(format.displayName) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Hint(formatDescription(ui.format))

        // ------------------------------------------------------------- dpi
        SectionTitle("Quality (DPI)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ExportDefaults.DPI_OPTIONS.forEach { dpi ->
                FilterChip(
                    selected = ui.dpi == dpi,
                    onClick = { viewModel.setDpi(dpi) },
                    enabled = !ui.isExporting,
                    label = { Text("$dpi · ${dpiLabel(dpi)}") },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Hint("300 DPI matches standard print quality. 600 DPI is sharper for very fine text and IDs.")

        // ------------------------------------------------------ target size
        SectionTitle("Target file size (exact size)")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("KB", "MB").forEach { unit ->
                FilterChip(
                    selected = ui.targetSizeUnit == unit,
                    onClick = { viewModel.setTargetSizeUnit(unit) },
                    enabled = !ui.isExporting,
                    label = { Text(unit) },
                )
            }
        }
        OutlinedTextField(
            value = ui.targetKbText,
            onValueChange = viewModel::setTargetKbText,
            enabled = !ui.isExporting,
            singleLine = true,
            label = { Text("Target size") },
            placeholder = { Text("Leave empty for best quality") },
            suffix = { Text(ui.targetSizeUnit) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            supportingText = {
                Text("Har format (PDF/JPG/PNG/WebP) ke liye exact size — quality/DPI auto-tune hoga ±10% ke andar. E.g. 200 KB ya 1.5 MB.")
            },
            modifier = Modifier.fillMaxWidth(),
        )

        // ----------------------------------------------------------- pages
        SectionTitle("Pages")
        if (ui.pageCount > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = ui.selection == PageSelection.ALL,
                    onClick = { viewModel.setSelection(PageSelection.ALL) },
                    enabled = !ui.isExporting,
                    label = { Text("All pages (${ui.pageCount})") },
                )
                FilterChip(
                    selected = ui.selection == PageSelection.CURRENT,
                    onClick = { viewModel.setSelection(PageSelection.CURRENT) },
                    enabled = !ui.isExporting,
                    label = { Text("This page (${ui.currentPageIndex + 1})") },
                )
                FilterChip(
                    selected = ui.selection == PageSelection.RANGE,
                    onClick = { viewModel.setSelection(PageSelection.RANGE) },
                    enabled = !ui.isExporting,
                    label = { Text("Page range") },
                )
            }
            if (ui.selection == PageSelection.RANGE) {
                OutlinedTextField(
                    value = ui.pageRangeText,
                    onValueChange = viewModel::setPageRangeText,
                    enabled = !ui.isExporting,
                    singleLine = true,
                    label = { Text("Pages to export (split)") },
                    placeholder = { Text("e.g. 1-3,5") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    supportingText = {
                        Text("Sirf ye pages export honge — badi PDF ko hisson me split karne ke liye. PDF me ye ek alag file banegi.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (ui.format != ExportFormat.PDF && ui.selection == PageSelection.ALL) {
                Hint("Raster formats create one file per page; PDF combines all selected pages into one file.")
            }
        } else {
            Hint("1 page selected")
        }

        // --------------------------------------------------------- actions
        Spacer(Modifier.height(2.dp))
        Button(
            onClick = viewModel::export,
            enabled = !ui.isExporting && !ui.isSaving,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (ui.isExporting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(10.dp))
                Text("Exporting…")
            } else {
                Text("Export ${ui.format.displayName}")
            }
        }

        if (ui.isExporting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Hint("Rendering pages at ${ui.dpi} DPI. Large pages can take a few seconds.")
        }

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

        ui.result?.let { result ->
            ExportResultCard(
                result = result,
                savedNames = ui.savedNames,
                isSaving = ui.isSaving,
                onShare = viewModel::shareResult,
                onSave = viewModel::saveResult,
            )
        }

        Hint(
            "Exports are temporary copies saved on this device and auto-deleted after 24 hours. " +
                "Your original files are never modified and nothing is uploaded.",
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ExportResultCard(
    result: ExportResult,
    savedNames: List<String>,
    isSaving: Boolean,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(32.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${result.format.displayName} ready",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatBytes(result.totalBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            result.files.forEach { file ->
                ExportedFileRow(file)
            }

            if (result.files.size > 1) {
                Hint("Each page is saved as its own ${result.format.displayName} file.")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onShare,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share")
                }
                OutlinedButton(
                    onClick = onSave,
                    enabled = !isSaving,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSaving) "Saving…" else "Save")
                }
            }

            if (savedNames.isNotEmpty()) {
                val label = if (savedNames.size == 1) savedNames.first() else "${savedNames.size} files"
                Text(
                    text = "Saved $label to Downloads/DocStudio",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun ExportedFileRow(file: ExportedFile) {
    Column(
        modifier = Modifier
            .fillMaxWidth(),
    ) {
        Text(
            text = file.file.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${file.widthPx} × ${file.heightPx} px · ${formatBytes(file.sizeBytes)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val targetKb = file.targetKb
        if (targetKb != null) {
            val within = file.targetWithinTolerance == true
            Text(
                text = if (within) {
                    "Target $targetKb KB · within ±10%"
                } else {
                    "Target $targetKb KB · closest possible size for this page"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (within) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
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
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun formatDescription(format: ExportFormat): String = when (format) {
    ExportFormat.PDF -> "One multi-page PDF with the exact paper size (mm). Best for printing and official forms."
    ExportFormat.JPG -> "Small photo-style files. Good for WhatsApp, email and online forms."
    ExportFormat.PNG -> "Lossless quality with sharp text. Files are larger than JPG."
    ExportFormat.WEBP -> "Modern compressed format with small files and good quality."
}

private fun dpiLabel(dpi: Int): String = when (dpi) {
    150 -> "Draft"
    300 -> "Print"
    600 -> "Best"
    else -> "$dpi"
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** Size in millimetres summary shared with the print preview. */
fun pageSizeLabel(size: PageSize, dpi: Int): String {
    val px = RenderMath.outputSizeFor(size, dpi)
    return String.format(Locale.US, "%.1f × %.1f mm · %d × %d px", size.widthMm, size.heightMm, px.width, px.height)
}
