package com.docstudio.feature.home

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.agent.AgentEndpoint
import com.docstudio.core.agent.AgentException
import com.docstudio.core.agent.AgentInboxItem
import com.docstudio.core.agent.AgentPrintRequest
import com.docstudio.core.agent.HttpAgentClient
import com.docstudio.core.common.coroutines.DefaultDispatcher
import com.docstudio.core.common.coroutines.IoDispatcher
import com.docstudio.core.common.time.TimeProvider
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.datastore.AgentSettings
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.files.AssetStore
import com.docstudio.core.files.ProjectFiles
import com.docstudio.core.image.QrCodeGenerator
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.Page
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.Project
import com.docstudio.core.model.ProjectSummary
import com.docstudio.core.model.newDocumentId
import com.docstudio.core.print.FileSharing
import com.docstudio.core.templates.IdCardTemplate
import com.docstudio.core.templates.PassportStandard
import com.docstudio.core.templates.QrPosterContent
import com.docstudio.core.templates.SheetSize
import com.docstudio.core.templates.buildIdCardSheetProject
import com.docstudio.core.templates.buildPassportSheetProject
import com.docstudio.core.templates.buildQrPosterProject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface HomeUiState {
    data object Loading : HomeUiState
    data class Content(val projects: List<ProjectCardUi>) : HomeUiState
}

/** One-shot navigation events emitted by [HomeViewModel]. */
sealed interface HomeEvent {
    /** Open the editor for the given project id. */
    data class OpenProject(val projectId: String) : HomeEvent

    /** Open the print preview for the given project id. */
    data class OpenPrint(val projectId: String) : HomeEvent

    /** Show a short message to the user (e.g. invalid QR input). */
    data class ShowMessage(val message: String) : HomeEvent
}

/** User input for a printable QR poster. */
data class QrPosterDraft(
    val title: String = "",
    val subtitle: String = "",
    val content: String = "",
    val caption: String = "",
    val footer: String = "",
)

data class ProjectCardUi(
    val id: String,
    val name: String,
    val pageCount: Int,
    val updatedAtMillis: Long,
    val remainingMillis: Long,
    val hasThumbnail: Boolean,
)

/** One file a customer sent to this shop through the QR intake page. */
data class ReceivedFileUi(
    val id: String,
    val title: String,
    val fileName: String,
    val contentType: String,
    val kind: String,
    val bytes: Long,
    val source: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
) {
    val isImage: Boolean get() = kind == "image" || contentType.startsWith("image/")
    val isPdf: Boolean get() = kind == "pdf" || contentType == "application/pdf"
    val kindLabel: String get() = if (isPdf) "PDF" else "Photo"
}

/** State of the Received files section on Home. */
data class ReceivedFilesUiState(
    val agentPaired: Boolean = false,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val relayConfigured: Boolean = true,
    val items: List<ReceivedFileUi> = emptyList(),
    val error: String? = null,
    val busyItemId: String? = null,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val projectRepository: ProjectRepository,
    private val projectFiles: ProjectFiles,
    private val timeProvider: TimeProvider,
    private val assetStore: AssetStore,
    private val settingsRepository: SettingsRepository,
    private val fileSharing: FileSharing,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    val uiState: StateFlow<HomeUiState> = combine(
        projectRepository.observeProjects(),
        tickerFlow(),
    ) { projects, now ->
        HomeUiState.Content(projects.map { it.toCardUi(now) })
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HomeUiState.Loading,
    )

    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    private val _isConverting = MutableStateFlow(false)
    val isConverting: StateFlow<Boolean> = _isConverting.asStateFlow()

    private val _convertingName = MutableStateFlow("")
    val convertingName: StateFlow<String> = _convertingName.asStateFlow()

    private val _receivedFiles = MutableStateFlow(ReceivedFilesUiState())
    val receivedFiles: StateFlow<ReceivedFilesUiState> = _receivedFiles.asStateFlow()

    /** Selected offline (LAN) / online (cloud relay + LAN) mode from Settings. */
    val connectionMode: StateFlow<ConnectionMode> = settingsRepository.appPreferences
        .map { it.connectionMode }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ConnectionMode.OFFLINE,
        )

    fun createProject() {
        viewModelScope.launch {
            val details = projectRepository.createProject(DEFAULT_PROJECT_NAME)
            _events.tryEmit(HomeEvent.OpenProject(details.project.id))
        }
    }

    /** Creates a ready-to-fill passport photo sheet for [standard] on [sheet]. */
    fun createPassportSheet(standard: PassportStandard, sheet: SheetSize) {
        viewModelScope.launch {
            try {
                val project = buildPassportSheetProject(standard = standard, sheet = sheet)
                val details = projectRepository.saveProject(project)
                _events.tryEmit(HomeEvent.OpenProject(details.project.id))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _events.tryEmit(HomeEvent.ShowMessage("Could not create the passport sheet."))
            }
        }
    }

    /** Creates a front + back ID card sheet at actual card size on A4. */
    fun createIdCardSheet(template: IdCardTemplate) {
        viewModelScope.launch {
            try {
                val project = buildIdCardSheetProject(template)
                val details = projectRepository.saveProject(project)
                _events.tryEmit(HomeEvent.OpenProject(details.project.id))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _events.tryEmit(HomeEvent.ShowMessage("Could not create the ID card sheet."))
            }
        }
    }

    /** Generates an offline QR code, stores it as a project asset and opens the poster. */
    fun createQrPoster(draft: QrPosterDraft) {
        val content = draft.content.trim()
        if (content.isEmpty()) {
            _events.tryEmit(HomeEvent.ShowMessage("Enter a link, UPI ID or text for the QR code."))
            return
        }
        viewModelScope.launch {
            try {
                val projectId = newDocumentId()
                val png = withContext(defaultDispatcher) {
                    QrCodeGenerator.encodeToPng(content, QR_PNG_SIZE)
                }
                if (png == null) {
                    _events.tryEmit(HomeEvent.ShowMessage("This text is too long to fit in a QR code."))
                    return@launch
                }
                val stored = assetStore.storeBytes(projectId, png, "qr.png", "image/png")
                val project = buildQrPosterProject(
                    projectId = projectId,
                    content = QrPosterContent(
                        title = draft.title.trim().ifBlank { "QR poster" },
                        subtitle = draft.subtitle.trim(),
                        caption = draft.caption.trim().ifBlank { "Scan to open" },
                        footer = draft.footer.trim(),
                        qrAssetPath = stored.relativePath,
                    ),
                )
                val details = projectRepository.saveProject(project)
                _events.tryEmit(HomeEvent.OpenProject(details.project.id))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _events.tryEmit(HomeEvent.ShowMessage("Could not create the QR poster."))
            }
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            projectRepository.deleteProject(projectId)
            projectFiles.deleteProjectFiles(projectId)
        }
    }

    // ------------------------------------------------------------ received files (QR intake)

    /** Loads the shop's Received files from the relay through the paired PC agent. */
    fun refreshReceivedFiles() {
        if (_receivedFiles.value.loading) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            val mode = settingsRepository.appPreferences.first().connectionMode
            if (!agent.isPaired || mode != ConnectionMode.ONLINE) {
                _receivedFiles.update {
                    it.copy(
                        agentPaired = agent.isPaired,
                        loading = false,
                        loaded = true,
                        relayConfigured = true,
                        items = emptyList(),
                        error = null,
                        busyItemId = null,
                    )
                }
                return@launch
            }
            _receivedFiles.update { it.copy(agentPaired = true, loading = true, error = null) }
            try {
                val envelope = agentClient(agent).inbox()
                _receivedFiles.update {
                    it.copy(
                        loading = false,
                        loaded = true,
                        relayConfigured = envelope.configured,
                        items = envelope.items.map { item -> item.toUi() },
                        error = null,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _receivedFiles.update {
                    it.copy(loading = false, loaded = true, error = error.message ?: "Could not load Received files.")
                }
            } catch (error: Exception) {
                _receivedFiles.update {
                    it.copy(loading = false, loaded = true, error = error.message ?: "Could not load Received files.")
                }
            }
        }
    }

    /** Opens a Received photo in the editor so it can be edited, exported or printed. */
    fun editReceivedFile(item: ReceivedFileUi) {
        if (!item.isImage) {
            _events.tryEmit(HomeEvent.ShowMessage("Only photos can be edited. Use Print or Share for PDF files."))
            return
        }
        openReceivedPhoto(item, openPrint = false)
    }

    /** Prints a Received file: photos open print preview, PDFs go to the PC print queue. */
    fun printReceivedFile(item: ReceivedFileUi) {
        if (item.isPdf) {
            printReceivedPdf(item)
        } else {
            openReceivedPhoto(item, openPrint = true)
        }
    }

    /** Downloads the original Received file and opens the Android share sheet. */
    fun shareReceivedFile(item: ReceivedFileUi) {
        if (_receivedFiles.value.busyItemId != null) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            if (!agent.isPaired) {
                _events.tryEmit(HomeEvent.ShowMessage(PAIR_AGENT_MESSAGE))
                return@launch
            }
            _receivedFiles.update { it.copy(busyItemId = item.id) }
            try {
                val bytes = agentClient(agent).inboxFile(item.id)
                if (bytes.isEmpty()) throw IllegalStateException("The file is empty.")
                val file = withContext(ioDispatcher) { writeReceivedFile(item, bytes) }
                val mime = item.contentType.ifBlank { "application/octet-stream" }
                val shared = fileSharing.shareFiles(
                    files = listOf(file),
                    mimeType = mime,
                    title = item.fileName.ifBlank { item.title },
                    chooserTitle = "Share received file",
                )
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(
                    HomeEvent.ShowMessage(
                        if (shared) "Choose an app to share \"${item.title}\"."
                        else "No app was available to share this file.",
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not share the Received file."))
            }
        }
    }

    /** Removes a Received file from the relay inbox (bytes and metadata). */
    fun deleteReceivedFile(item: ReceivedFileUi) {
        if (_receivedFiles.value.busyItemId != null) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            if (!agent.isPaired) {
                _events.tryEmit(HomeEvent.ShowMessage(PAIR_AGENT_MESSAGE))
                return@launch
            }
            _receivedFiles.update { it.copy(busyItemId = item.id) }
            try {
                agentClient(agent).deleteInboxItem(item.id)
                withContext(ioDispatcher) {
                    File(File(projectFiles.rootDir(), RECEIVED_DIR), item.id).deleteRecursively()
                }
                _receivedFiles.update {
                    it.copy(
                        busyItemId = null,
                        items = it.items.filterNot { old -> old.id == item.id },
                    )
                }
                _events.tryEmit(HomeEvent.ShowMessage("Removed \"${item.title}\" from Received files."))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not delete the Received file."))
            }
        }
    }

    private fun openReceivedPhoto(item: ReceivedFileUi, openPrint: Boolean) {
        if (_receivedFiles.value.busyItemId != null) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            if (!agent.isPaired) {
                _events.tryEmit(HomeEvent.ShowMessage(PAIR_AGENT_MESSAGE))
                return@launch
            }
            _receivedFiles.update { it.copy(busyItemId = item.id) }
            try {
                val bytes = agentClient(agent).inboxFile(item.id)
                if (bytes.isEmpty()) throw IllegalStateException("The file is empty.")
                val (width, height) = withContext(defaultDispatcher) { imageSize(bytes) }
                val projectId = newDocumentId()
                val stored = assetStore.storeBytes(
                    projectId = projectId,
                    bytes = bytes,
                    fileName = item.fileName.ifBlank { "photo.jpg" },
                    mimeType = item.contentType.ifBlank { null },
                )
                val title = item.title.trim().ifBlank {
                    item.fileName.substringBeforeLast('.').ifBlank { "Received photo" }
                }.take(80)
                val project = Project(
                    id = projectId,
                    name = title,
                    pages = listOf(photoPage(width, height, stored.relativePath, title)),
                )
                projectRepository.saveProject(project)
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(if (openPrint) HomeEvent.OpenPrint(projectId) else HomeEvent.OpenProject(projectId))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not open the Received photo."))
            }
        }
    }

    private fun printReceivedPdf(item: ReceivedFileUi) {
        if (_receivedFiles.value.busyItemId != null) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            if (!agent.isPaired) {
                _events.tryEmit(HomeEvent.ShowMessage(PAIR_AGENT_MESSAGE))
                return@launch
            }
            _receivedFiles.update { it.copy(busyItemId = item.id) }
            try {
                val defaults = settingsRepository.appPreferences.first().printDefaults.normalized()
                val client = agentClient(agent)
                val bytes = client.inboxFile(item.id)
                if (bytes.isEmpty()) throw IllegalStateException("The file is empty.")
                val job = client.submitJob(
                    AgentPrintRequest(
                        title = item.title.ifBlank { item.fileName.ifBlank { "Received document" } },
                        printer = agent.printer,
                        copies = defaults.copies,
                        duplex = defaults.duplex,
                        color = defaults.color,
                        fileName = item.fileName.ifBlank { "document.pdf" },
                        source = "received",
                    ),
                    bytes,
                )
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(HomeEvent.ShowMessage("Sent \"${job.title}\" to the PC print queue (${job.statusLabel})."))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _receivedFiles.update { it.copy(busyItemId = null) }
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not send the PDF to the PC print queue."))
            }
        }
    }

    private fun agentClient(agent: AgentSettings): HttpAgentClient =
        HttpAgentClient(AgentEndpoint(agent.host, agent.port, agent.token))

    private fun imageSize(bytes: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        val width = options.outWidth
        val height = options.outHeight
        return if (width > 0 && height > 0) width to height else 1 to 1
    }

    /** One photo page sized to the photo's aspect ratio (long side 6 in / 152.4 mm). */
    private fun photoPage(width: Int, height: Int, assetPath: String, title: String): Page {
        val aspect = width.toDouble() / height.toDouble().coerceAtLeast(1.0)
        val longSide = PHOTO_LONG_SIDE_MM
        val pageWidth: Double
        val pageHeight: Double
        if (aspect >= 1.0) {
            pageWidth = longSide
            pageHeight = (longSide / aspect).coerceAtLeast(MIN_PHOTO_SIDE_MM)
        } else {
            pageHeight = longSide
            pageWidth = (longSide * aspect).coerceAtLeast(MIN_PHOTO_SIDE_MM)
        }
        return Page(
            size = PageSize(pageWidth, pageHeight),
            layers = listOf(
                ImageLayer(
                    name = title.ifBlank { "Photo" }.take(40),
                    transform = LayerTransform(xMm = 0.0, yMm = 0.0, widthMm = pageWidth, heightMm = pageHeight),
                    assetPath = assetPath,
                ),
            ),
        )
    }

    private fun writeReceivedFile(item: ReceivedFileUi, bytes: ByteArray): File {
        val dir = File(File(projectFiles.rootDir(), RECEIVED_DIR), item.id)
        if (!dir.exists()) dir.mkdirs()
        val safeName = item.fileName
            .ifBlank { if (item.isPdf) "document.pdf" else "photo.jpg" }
            .replace('/', '_')
            .replace('\\', '_')
            .take(80)
            .ifBlank { "received-file" }
        val file = File(dir, safeName)
        file.writeBytes(bytes)
        return file
    }

    // ------------------------------------------------------------ office conversion

    /**
     * Converts an Office document to PDF using the paired PC agent (Phase 5).
     * The converted PDF is saved to Downloads and then shared.
     */
    fun convertOfficeDocument(uri: Uri, displayName: String) {
        if (_isConverting.value) return
        viewModelScope.launch {
            val agent = settingsRepository.agentSettings.first()
            if (!agent.isPaired) {
                _events.tryEmit(HomeEvent.ShowMessage("Pair a PC agent in Print preview first (LAN), then try Office conversion again."))
                return@launch
            }
            _isConverting.value = true
            _convertingName.value = displayName
            try {
                val maxBytes = 50L * 1024 * 1024
                val bytes = withContext(ioDispatcher) {
                    val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    if (size > maxBytes) throw IllegalStateException("This file is larger than 50 MB. Use a smaller file.")
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } ?: throw IllegalStateException("Could not read the selected file.")
                if (bytes.isEmpty()) throw IllegalStateException("The selected file is empty.")
                if (bytes.size.toLong() > maxBytes) throw IllegalStateException("This file is larger than 50 MB. Use a smaller file.")
                val client = HttpAgentClient(AgentEndpoint(agent.host, agent.port, agent.token))
                val converted = client.convertOfficeToPdf(displayName, bytes)
                // Stored under <files>/docstudio/** so FileProvider can share it.
                val outDir = File(File(context.filesDir, "docstudio"), "converted").apply { mkdirs() }
                val outFile = File(outDir, converted.fileName.ifBlank { "converted.pdf" })
                withContext(ioDispatcher) { outFile.writeBytes(converted.bytes) }
                val saved = fileSharing.saveToDownloads(outFile, outFile.name, "application/pdf")
                val shared = fileSharing.shareFiles(
                    files = listOf(outFile),
                    mimeType = "application/pdf",
                    title = outFile.name,
                    chooserTitle = "Share converted PDF",
                )
                val msg = when {
                    saved != null && shared -> "Converted PDF saved to ${saved.locationLabel}."
                    saved != null -> "Converted PDF saved to ${saved.locationLabel}."
                    shared -> "Converted PDF ready to share."
                    else -> "Converted PDF created, but no app was available to open/share it."
                }
                _events.tryEmit(HomeEvent.ShowMessage(msg))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not convert the document."))
            } catch (error: Exception) {
                _events.tryEmit(HomeEvent.ShowMessage(error.message ?: "Could not convert the document."))
            } finally {
                _isConverting.value = false
                _convertingName.value = ""
            }
        }
    }

    /** Emits the current time immediately and then every 30 seconds. */
    private fun tickerFlow(): Flow<Long> = flow {
        while (true) {
            emit(timeProvider.nowMillis())
            delay(TICK_INTERVAL_MILLIS)
        }
    }

    private fun ProjectSummary.toCardUi(nowMillis: Long): ProjectCardUi = ProjectCardUi(
        id = id,
        name = name,
        pageCount = pageCount,
        updatedAtMillis = updatedAtMillis,
        remainingMillis = remainingMillis(nowMillis),
        hasThumbnail = thumbnailPath != null,
    )

    private fun AgentInboxItem.toUi(): ReceivedFileUi = ReceivedFileUi(
        id = id,
        title = title.ifBlank { fileName.ifBlank { if (isPdf) "Document" else "Photo" } },
        fileName = fileName,
        contentType = contentType,
        kind = kind,
        bytes = bytes,
        source = source,
        createdAtMillis = createdAt,
        expiresAtMillis = expiresAt,
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val TICK_INTERVAL_MILLIS = 30_000L
        const val DEFAULT_PROJECT_NAME = "Untitled document"
        const val QR_PNG_SIZE = 1024
        const val RECEIVED_DIR = "received"
        const val PHOTO_LONG_SIDE_MM = 152.4
        const val MIN_PHOTO_SIDE_MM = 20.0
        const val PAIR_AGENT_MESSAGE =
            "Pair the shop's PC agent from Settings → Shop setup or Print preview (same Wi-Fi) to load Received files."
    }
}
