package com.docstudio.feature.home

import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.ads.DocStudioNativeAd
import com.docstudio.core.common.format.formatRemainingTime
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.templates.IdCardTemplate
import com.docstudio.core.templates.PassportStandard
import com.docstudio.core.templates.SheetSize
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(
    onOpenProject: (String) -> Unit,
    onOpenPrint: (String) -> Unit = {},
    onOpenSetup: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isConverting by viewModel.isConverting.collectAsStateWithLifecycle()
    val convertingName by viewModel.convertingName.collectAsStateWithLifecycle()
    val receivedFiles by viewModel.receivedFiles.collectAsStateWithLifecycle()
    val connectionMode by viewModel.connectionMode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val officePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri) ?: "document"
            viewModel.convertOfficeDocument(uri, name)
        }
    }

    // Received files come from the cloud relay inbox, so they load only in Online mode.
    LaunchedEffect(connectionMode) {
        if (connectionMode == ConnectionMode.ONLINE) viewModel.refreshReceivedFiles()
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is HomeEvent.OpenProject -> onOpenProject(event.projectId)
                is HomeEvent.OpenPrint -> onOpenPrint(event.projectId)
                is HomeEvent.ShowMessage -> Toast.makeText(context, event.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    HomeScreenContent(
        uiState = uiState,
        receivedFiles = receivedFiles,
        connectionMode = connectionMode,
        onOpenSetup = onOpenSetup,
        isConverting = isConverting,
        convertingName = convertingName,
        onCreateProject = viewModel::createProject,
        onDeleteProject = viewModel::deleteProject,
        onOpenProject = onOpenProject,
        onCreatePassportSheet = viewModel::createPassportSheet,
        onCreateIdCardSheet = viewModel::createIdCardSheet,
        onCreateQrPoster = viewModel::createQrPoster,
        onConvertOffice = {
            officePicker.launch(
                arrayOf(
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.oasis.opendocument.presentation",
                    "text/plain",
                    "text/csv",
                    "application/rtf",
                ),
            )
        },
        onRefreshReceived = viewModel::refreshReceivedFiles,
        onEditReceived = viewModel::editReceivedFile,
        onPrintReceived = viewModel::printReceivedFile,
        onShareReceived = viewModel::shareReceivedFile,
        onDeleteReceived = viewModel::deleteReceivedFile,
        modifier = modifier,
    )
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreenContent(
    uiState: HomeUiState,
    receivedFiles: ReceivedFilesUiState = ReceivedFilesUiState(),
    connectionMode: ConnectionMode = ConnectionMode.OFFLINE,
    onOpenSetup: () -> Unit = {},
    onCreateProject: () -> Unit,
    onDeleteProject: (String) -> Unit,
    onOpenProject: (String) -> Unit = {},
    onCreatePassportSheet: (PassportStandard, SheetSize) -> Unit = { _, _ -> },
    onCreateIdCardSheet: (IdCardTemplate) -> Unit = {},
    onCreateQrPoster: (QrPosterDraft) -> Unit = {},
    onConvertOffice: () -> Unit = {},
    onRefreshReceived: () -> Unit = {},
    onEditReceived: (ReceivedFileUi) -> Unit = {},
    onPrintReceived: (ReceivedFileUi) -> Unit = {},
    onShareReceived: (ReceivedFileUi) -> Unit = {},
    onDeleteReceived: (ReceivedFileUi) -> Unit = {},
    isConverting: Boolean = false,
    convertingName: String = "",
    modifier: Modifier = Modifier,
) {
    var projectPendingDelete by remember { mutableStateOf<ProjectCardUi?>(null) }
    var receivedPendingDelete by remember { mutableStateOf<ReceivedFileUi?>(null) }
    var showNewSheet by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "DocStudio",
                        fontWeight = FontWeight.Bold,
                    )
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 1.dp) {
                DocStudioNativeAd(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showNewSheet = true },
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text("New document") },
            )
        },
    ) { innerPadding ->
        when (val state = uiState) {
            HomeUiState.Loading -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            is HomeUiState.Content -> HomeList(
                projects = state.projects,
                receivedFiles = receivedFiles,
                connectionMode = connectionMode,
                onOpenSetup = onOpenSetup,
                onOpenProject = onOpenProject,
                onDeleteProject = { projectPendingDelete = it },
                onRefreshReceived = onRefreshReceived,
                onEditReceived = onEditReceived,
                onPrintReceived = onPrintReceived,
                onShareReceived = onShareReceived,
                onDeleteReceived = { receivedPendingDelete = it },
                onNewDocument = { showNewSheet = true },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )
        }
    }

    projectPendingDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { projectPendingDelete = null },
            title = { Text("Delete project?") },
            text = {
                Text("\"${project.name}\" and all of its imported files will be removed from this device.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProject(project.id)
                        projectPendingDelete = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { projectPendingDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    receivedPendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { receivedPendingDelete = null },
            title = { Text("Remove received file?") },
            text = {
                Text("\"${item.title}\" will be deleted from the shop's received files on the relay. This cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteReceived(item)
                        receivedPendingDelete = null
                    },
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { receivedPendingDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showNewSheet) {
        NewProjectSheet(
            onDismiss = { if (!isConverting) showNewSheet = false },
            onCreateBlank = {
                showNewSheet = false
                onCreateProject()
            },
            onCreatePassportSheet = { standard, sheet ->
                showNewSheet = false
                onCreatePassportSheet(standard, sheet)
            },
            onCreateIdCardSheet = { template ->
                showNewSheet = false
                onCreateIdCardSheet(template)
            },
            onCreateQrPoster = { draft ->
                showNewSheet = false
                onCreateQrPoster(draft)
            },
            onConvertOffice = {
                if (!isConverting) onConvertOffice()
            },
        )
    }

    if (isConverting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Converting document") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(
                        if (convertingName.isBlank()) "Sending to your paired PC agent for Office-to-PDF conversion…"
                        else "Converting “$convertingName” via your paired PC agent…"
                    )
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun HomeList(
    projects: List<ProjectCardUi>,
    receivedFiles: ReceivedFilesUiState,
    connectionMode: ConnectionMode,
    onOpenSetup: () -> Unit,
    onOpenProject: (String) -> Unit,
    onDeleteProject: (ProjectCardUi) -> Unit,
    onRefreshReceived: () -> Unit,
    onEditReceived: (ReceivedFileUi) -> Unit,
    onPrintReceived: (ReceivedFileUi) -> Unit,
    onShareReceived: (ReceivedFileUi) -> Unit,
    onDeleteReceived: (ReceivedFileUi) -> Unit,
    onNewDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (connectionMode == ConnectionMode.ONLINE) {
            item(key = "received-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Received files",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Photos & PDFs from your QR intake page",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (receivedFiles.loading) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = onRefreshReceived) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Received files")
                        }
                    }
                }
            }

            if (receivedFiles.loaded) {
                when {
                    !receivedFiles.agentPaired -> item(key = "received-unpaired") {
                        ReceivedInfoCard(
                            text = "Pair your shop's PC agent in Shop setup (Settings) or Print preview on the same Wi-Fi to load files customers send through your QR page.",
                        )
                    }
                    !receivedFiles.relayConfigured -> item(key = "received-norelay") {
                        ReceivedInfoCard(
                            text = "The relay is not configured on the PC agent yet. Add relay URL, shop id and token to the agent config to receive QR files.",
                        )
                    }
                    receivedFiles.error != null -> item(key = "received-error") {
                        ReceivedInfoCard(text = receivedFiles.error, isError = true)
                    }
                }
            }

            if (receivedFiles.items.isNotEmpty()) {
                items(items = receivedFiles.items, key = { "received-${it.id}" }) { item ->
                    ReceivedFileCard(
                        item = item,
                        busy = receivedFiles.busyItemId == item.id,
                        actionsEnabled = receivedFiles.busyItemId == null,
                        onEdit = { onEditReceived(item) },
                        onPrint = { onPrintReceived(item) },
                        onShare = { onShareReceived(item) },
                        onDelete = { onDeleteReceived(item) },
                    )
                }
            } else if (
                receivedFiles.loaded &&
                receivedFiles.agentPaired &&
                receivedFiles.relayConfigured &&
                receivedFiles.error == null
            ) {
                item(key = "received-empty") {
                    ReceivedInfoCard(
                        text = "No files yet. Share the QR intake poster from the Shop tab — new photos and PDFs appear here.",
                    )
                }
            }
        } else {
            item(key = "offline-mode") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline mode — LAN printing",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "PC agent and system print work without internet. Switch to Online in Settings for the QR intake page and Received files.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onOpenSetup) { Text("Setup") }
                    }
                }
            }
        }

        item(key = "projects-header") {
            Text(
                text = "Recent projects",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        if (projects.isEmpty()) {
            item(key = "projects-empty") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "No projects yet",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Start a new project to edit documents, make passport photos or print with accurate settings. Everything is auto-deleted after 24 hours.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onNewDocument) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("New document")
                        }
                    }
                }
            }
        } else {
            items(items = projects, key = { it.id }) { project ->
                ProjectCard(
                    project = project,
                    onOpenClick = { onOpenProject(project.id) },
                    onDeleteClick = { onDeleteProject(project) },
                )
            }
        }
    }
}

@Composable
private fun ReceivedInfoCard(
    text: String,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun ReceivedFileCard(
    item: ReceivedFileUi,
    busy: Boolean,
    actionsEnabled: Boolean,
    onEdit: () -> Unit,
    onPrint: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sizeLabel = remember(item.bytes) { Formatter.formatShortFileSize(context, item.bytes) }
    val remainingMillis = remember(item.expiresAtMillis) {
        (item.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L)
    }
    ElevatedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (item.isPdf) Icons.Rounded.Description else Icons.Rounded.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${item.kindLabel} · $sizeLabel · ${item.fileName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.expiresAtMillis > 0) {
                        Spacer(Modifier.height(3.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Expires in ${formatRemainingTime(remainingMillis)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.isImage) {
                    TextButton(onClick = onEdit, enabled = actionsEnabled) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Edit")
                    }
                }
                TextButton(onClick = onPrint, enabled = actionsEnabled) {
                    Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Print")
                }
                TextButton(onClick = onShare, enabled = actionsEnabled) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Share")
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDelete, enabled = actionsEnabled) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remove ${item.title}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectCard(
    project: ProjectCardUi,
    onOpenClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val pageLabel = if (project.pageCount == 1) "1 page" else "${project.pageCount} pages"
                Text(
                    text = "$pageLabel · Edited ${formatEditedAt(project.updatedAtMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Auto-deletes in ${formatRemainingTime(project.remainingMillis)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            IconButton(onClick = onDeleteClick) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete ${project.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun formatEditedAt(updatedAtMillis: Long): String = remember(updatedAtMillis) {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(updatedAtMillis))
}
