package com.docstudio.feature.printpreview

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.agent.AgentAddress
import com.docstudio.core.agent.AgentDiscovery
import com.docstudio.core.agent.AgentEndpoint
import com.docstudio.core.agent.AgentException
import com.docstudio.core.agent.AgentJob
import com.docstudio.core.agent.AgentJobStatus
import com.docstudio.core.agent.AgentPing
import com.docstudio.core.agent.AgentPrintRequest
import com.docstudio.core.agent.AgentPrinter
import com.docstudio.core.agent.AgentPrintersResponse
import com.docstudio.core.agent.AgentProtocol
import com.docstudio.core.agent.AgentSoftwareInfo
import com.docstudio.core.agent.AgentProtocolException
import com.docstudio.core.agent.DiscoveredAgent
import com.docstudio.core.agent.HttpAgentClient
import com.docstudio.core.agent.HttpRelayClient
import com.docstudio.core.agent.RelayAddress
import com.docstudio.core.agent.RelayHttpException
import com.docstudio.core.agent.RelayJob
import com.docstudio.core.agent.RelayJobStatus
import com.docstudio.core.agent.RelayPing
import com.docstudio.core.agent.RelayProtocol
import com.docstudio.core.agent.RelayProtocolException
import com.docstudio.core.agent.RelayUnreachableException
import com.docstudio.core.database.ProjectDraftCache
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.datastore.AgentSettings
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.PrintDefaults
import com.docstudio.core.datastore.RelaySettings
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.PaperPreset
import com.docstudio.core.model.Project
import com.docstudio.core.print.FileSharing
import com.docstudio.core.print.IppPrintClient
import com.docstudio.core.print.IppPrintException
import com.docstudio.core.print.SystemPrintService
import com.docstudio.core.rendering.DocumentExporter
import com.docstudio.core.rendering.DocumentRenderer
import com.docstudio.core.rendering.ExportDefaults
import com.docstudio.core.rendering.ExportException
import com.docstudio.core.rendering.ExportFormat
import com.docstudio.core.rendering.ExportRequest
import com.docstudio.core.rendering.ExportResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject

enum class PrintLoadState { LOADING, CONTENT, ERROR }

data class PrintPreviewUiState(
    val loadState: PrintLoadState = PrintLoadState.LOADING,
    val projectName: String = "",
    val pageCount: Int = 1,
    val selectedPageIndex: Int = 0,
    val previews: List<Bitmap> = emptyList(),
    val pageSizes: List<PageSize> = emptyList(),
    val pageAspects: List<Float> = emptyList(),
    val pageSummaries: List<String> = emptyList(),
    val dpi: Int = ExportDefaults.DEFAULT_DPI,
    val isPreparingPdf: Boolean = false,
    val preparedPdf: ExportResult? = null,
    val errorMessage: String? = null,
    val loadError: String? = null,
)

/** State of the optional DocStudio PC agent link used for wired USB / shared printers. */
data class AgentUiState(
    val settings: AgentSettings = AgentSettings(),
    val discovered: List<DiscoveredAgent> = emptyList(),
    val isDiscovering: Boolean = false,
    val isConnecting: Boolean = false,
    val connected: Boolean = false,
    val ping: AgentPing? = null,
    val printers: List<AgentPrinter> = emptyList(),
    val defaultPrinter: String = "",
    /** Shop default printer saved on the PC (wired or Wi-Fi); blank if none saved yet. */
    val savedPrinter: String = "",
    val selectedPrinter: String = "",
    val isSavingPrinter: Boolean = false,
    val copies: Int = 1,
    val duplex: Boolean = false,
    val color: Boolean = true,
    val isSubmitting: Boolean = false,
    val activeJob: AgentJob? = null,
    /** Details of the PC agent software, when loaded through the agent connection. */
    val software: AgentSoftwareInfo? = null,
    val isSoftwareBusy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
) {
    val isPaired: Boolean get() = settings.isPaired
    val canPrint: Boolean get() = connected && selectedPrinter.isNotBlank() && !isSubmitting
    val selectedPrinterStatus: String
        get() = printers.firstOrNull { it.name == selectedPrinter }?.statusLabel.orEmpty()
    val isSelectedSavedDefault: Boolean
        get() = selectedPrinter.isNotBlank() && selectedPrinter == savedPrinter
}

/**
 * State of the optional DocStudio cloud relay link. The relay delivers the PDF
 * to a shop PC even when the phone is on another network (mobile data, home
 * Wi-Fi); the shop is identified by the intake code from its QR link.
 */
data class RelayUiState(
    val settings: RelaySettings = RelaySettings(),
    val isChecking: Boolean = false,
    val reachable: Boolean = false,
    val relayVersion: String = "",
    val maxUploadBytes: Long = RelayProtocol.DEFAULT_MAX_PDF_BYTES,
    val retentionHours: Double = RelayProtocol.DEFAULT_RETENTION_HOURS,
    val isSubmitting: Boolean = false,
    val activeJob: RelayJob? = null,
    val receiptToken: String = "",
    val copies: Int = 1,
    val duplex: Boolean = false,
    val color: Boolean = true,
    val error: String? = null,
    val notice: String? = null,
) {
    val isPaired: Boolean get() = settings.isPaired
    val shopLabel: String get() = settings.shopName.ifBlank { "the shop" }
    val canPrint: Boolean get() = isPaired && !isSubmitting
}

/** Direct Wi-Fi IPP print (Phase 5): send PDF to an ipp:// printer URL. */
data class IppUiState(
    val printerUri: String = "",
    val copies: Int = 1,
    val color: Boolean = true,
    val duplex: Boolean = false,
    val isPrinting: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

@HiltViewModel
class PrintPreviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val projectRepository: ProjectRepository,
    private val draftCache: ProjectDraftCache,
    private val renderer: DocumentRenderer,
    private val exporter: DocumentExporter,
    private val systemPrintService: SystemPrintService,
    private val fileSharing: FileSharing,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(PrintPreviewUiState())
    val ui: StateFlow<PrintPreviewUiState> = _ui.asStateFlow()

    private val _agent = MutableStateFlow(AgentUiState())
    val agent: StateFlow<AgentUiState> = _agent.asStateFlow()

    private val _relay = MutableStateFlow(RelayUiState())
    val relay: StateFlow<RelayUiState> = _relay.asStateFlow()

    private val _ipp = MutableStateFlow(IppUiState())
    val ipp: StateFlow<IppUiState> = _ipp.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _connectionMode = MutableStateFlow(ConnectionMode.OFFLINE)
    /** Offline (LAN) or Online (cloud relay + LAN) mode from Settings. */
    val connectionMode: StateFlow<ConnectionMode> = _connectionMode.asStateFlow()

    private var printDefaults = PrintDefaults()
    private var appliedDefaults: PrintDefaults? = null
    private var dpiTouchedByUser = false

    private var project: Project? = null
    private var loadedKey: Pair<String, Int>? = null

    private val agentDiscovery = AgentDiscovery()
    private var agentConnectJob: Job? = null
    private var agentDiscoverJob: Job? = null
    private var agentPollJob: Job? = null

    private var relayCheckJob: Job? = null
    private var relayPollJob: Job? = null
    private var relayResumeHandled = false
    private var relayIdemKey: String? = null
    private var relayIdemSignature: String? = null

    init {
        viewModelScope.launch {
            settingsRepository.appPreferences.collect { prefs ->
                _connectionMode.value = prefs.connectionMode
                val incoming = prefs.printDefaults.normalized()
                val changed = appliedDefaults != incoming
                val previousDpi = printDefaults.dpi
                printDefaults = incoming
                if (changed) {
                    appliedDefaults = incoming
                    _agent.update { it.copy(copies = incoming.copies, color = incoming.color, duplex = incoming.duplex) }
                    _relay.update { it.copy(copies = incoming.copies, color = incoming.color, duplex = incoming.duplex) }
                    _ipp.update { it.copy(copies = incoming.copies, color = incoming.color, duplex = incoming.duplex) }
                    if (!dpiTouchedByUser && (previousDpi != incoming.dpi || _ui.value.dpi != incoming.dpi)) {
                        _ui.update { it.copy(dpi = incoming.dpi, preparedPdf = null) }
                    }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.agentSettings.collect { settings ->
                val previous = _agent.value.settings
                val selection = _agent.value.selectedPrinter
                _agent.update { state ->
                    state.copy(
                        settings = settings,
                        selectedPrinter = selection.ifBlank { settings.printer },
                    )
                }
                val endpointChanged = previous.host != settings.host ||
                    previous.port != settings.port ||
                    previous.token != settings.token
                if (settings.isPaired && endpointChanged) refreshAgent()
            }
        }
        viewModelScope.launch {
            settingsRepository.ippPrinterUri.collect { uri ->
                _ipp.update { state -> if (state.printerUri == uri) state else state.copy(printerUri = uri) }
            }
        }
        viewModelScope.launch {
            settingsRepository.relaySettings.collect { settings ->
                val previous = _relay.value.settings
                _relay.update { state -> state.copy(settings = settings) }
                if (!settings.isPaired) {
                    relayResumeHandled = false
                    return@collect
                }
                val pairingChanged = previous.baseUrl != settings.baseUrl ||
                    previous.shopId != settings.shopId ||
                    previous.intakeCode != settings.intakeCode
                if (!relayResumeHandled) {
                    relayResumeHandled = true
                    refreshRelay()
                } else if (pairingChanged) {
                    refreshRelay()
                }
            }
        }
    }

    fun load(projectId: String, pageIndex: Int) {
        val key = projectId to pageIndex
        if (loadedKey == key && _ui.value.loadState != PrintLoadState.ERROR) return
        loadedKey = key
        val initialDpi = if (dpiTouchedByUser) _ui.value.dpi else printDefaults.dpi
        _ui.value = PrintPreviewUiState(
            loadState = PrintLoadState.LOADING,
            selectedPageIndex = pageIndex,
            dpi = initialDpi,
        )
        viewModelScope.launch {
            val loaded = draftCache.get(projectId) ?: projectRepository.getProject(projectId)?.project
            if (loaded == null) {
                _ui.value = PrintPreviewUiState(
                    loadState = PrintLoadState.ERROR,
                    loadError = "This project is no longer available. Projects are deleted automatically after 24 hours.",
                )
                return@launch
            }
            project = loaded
            val clampedPage = pageIndex.coerceIn(0, loaded.pages.lastIndex)
            _ui.update {
                it.copy(
                    loadState = PrintLoadState.CONTENT,
                    projectName = loaded.name,
                    pageCount = loaded.pages.size,
                    selectedPageIndex = clampedPage,
                    pageSizes = loaded.pages.map { page -> page.size },
                    pageAspects = loaded.pages.map { page -> (page.size.widthMm / page.size.heightMm).toFloat() },
                    pageSummaries = loaded.pages.map { page -> formatPaper(page.size) },
                )
            }
            // Render lightweight page previews (not the print-resolution output).
            val previews = ArrayList<Bitmap>(loaded.pages.size)
            for (page in loaded.pages) {
                val bitmap = try {
                    renderer.renderPreview(page, loaded.id, PREVIEW_WIDTH_PX)
                } catch (cancellation: CancellationException) {
                    previews.forEach { if (!it.isRecycled) it.recycle() }
                    throw cancellation
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                if (bitmap != null) previews += bitmap
            }
            _ui.update { it.copy(previews = previews) }
        }
    }

    fun selectPage(index: Int) {
        val count = project?.pages?.size ?: return
        if (index in 0 until count) _ui.update { it.copy(selectedPageIndex = index) }
    }

    fun setDpi(dpi: Int) {
        if (dpi !in ExportDefaults.DPI_OPTIONS) return
        if (_ui.value.isPreparingPdf) return
        dpiTouchedByUser = true
        // A different DPI needs a freshly rendered PDF.
        _ui.update { it.copy(dpi = dpi, preparedPdf = null, errorMessage = null) }
    }

    /** Renders the project to a PDF at the selected DPI and opens Android's print dialog. */
    fun print() {
        val currentProject = project ?: return
        val state = _ui.value
        if (state.isPreparingPdf) return
        viewModelScope.launch {
            _ui.update { it.copy(isPreparingPdf = true, errorMessage = null) }
            try {
                val result = preparedResult(currentProject, state.dpi)
                val firstPage = currentProject.pages.first()
                val started = systemPrintService.printPdf(
                    context = context,
                    jobName = "${currentProject.name}.pdf",
                    pdfFile = result.files.first().file,
                    pageSize = firstPage.size,
                    pageCount = currentProject.pages.size,
                )
                if (started) {
                    _ui.update { it.copy(isPreparingPdf = false) }
                    _messages.tryEmit("Choose your printer and set scale to 100%.")
                } else {
                    _ui.update {
                        it.copy(
                            isPreparingPdf = false,
                            errorMessage = "No print service is available on this device.",
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: ExportException) {
                _ui.update {
                    it.copy(
                        isPreparingPdf = false,
                        errorMessage = error.message ?: "Could not prepare the PDF for printing.",
                    )
                }
            } catch (error: OutOfMemoryError) {
                _ui.update {
                    it.copy(
                        isPreparingPdf = false,
                        errorMessage = "Not enough memory at ${state.dpi} DPI. Try 300 DPI.",
                    )
                }
            } catch (error: Exception) {
                _ui.update {
                    it.copy(
                        isPreparingPdf = false,
                        errorMessage = "Could not prepare the PDF: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Shares the print-ready PDF through the system share sheet. */
    fun sharePdf() {
        val currentProject = project ?: return
        val state = _ui.value
        if (state.isPreparingPdf) return
        viewModelScope.launch {
            _ui.update { it.copy(isPreparingPdf = true, errorMessage = null) }
            try {
                val result = preparedResult(currentProject, state.dpi)
                _ui.update { it.copy(isPreparingPdf = false) }
                val started = fileSharing.shareFiles(
                    files = result.files.map { it.file },
                    mimeType = ExportFormat.PDF.mimeType,
                    title = "${currentProject.name}.pdf",
                    chooserTitle = "Share PDF",
                )
                if (!started) _messages.tryEmit("No app is available to share this PDF.")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: ExportException) {
                _ui.update {
                    it.copy(isPreparingPdf = false, errorMessage = error.message ?: "Could not prepare the PDF.")
                }
            } catch (error: Exception) {
                _ui.update {
                    it.copy(
                        isPreparingPdf = false,
                        errorMessage = "Could not prepare the PDF: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    private suspend fun preparedResult(currentProject: Project, dpi: Int): ExportResult {
        _ui.value.preparedPdf?.let { cached ->
            if (_ui.value.dpi == dpi) return cached
        }
        val result = exporter.export(
            currentProject,
            ExportRequest(
                format = ExportFormat.PDF,
                dpi = dpi,
                pageIndices = null,
            ),
        )
        _ui.update { it.copy(preparedPdf = result) }
        return result
    }

    // ------------------------------------------------------------ PC agent

    /** Looks for DocStudio PC agents on the local Wi-Fi/hotspot via UDP broadcast. */
    fun discoverAgents() {
        agentDiscoverJob?.cancel()
        agentDiscoverJob = viewModelScope.launch {
            _agent.update { it.copy(isDiscovering = true, error = null, notice = null) }
            try {
                val found = agentDiscovery.discover()
                _agent.update { state ->
                    state.copy(
                        isDiscovering = false,
                        discovered = found,
                        notice = if (found.isEmpty()) {
                            "No PC agent found on this Wi-Fi. Check that the agent is running, allow it through the PC firewall, or enter the address manually."
                        } else {
                            null
                        },
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isDiscovering = false,
                        error = "Could not search the local network: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /**
     * Pairs with a PC agent at [address] (host or host:port) and verifies the
     * [token] by fetching the printer list before saving anything.
     */
    fun pairAgent(address: String, portText: String, token: String, name: String = "") {
        val port = portText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (portText.isNotBlank() && (port == null || port !in 1..65535)) {
            _agent.update { it.copy(error = "Enter a port between 1 and 65535.") }
            return
        }
        val parsed = AgentAddress.parse(address, port ?: AgentProtocol.DEFAULT_PORT)
        if (parsed == null) {
            _agent.update {
                it.copy(error = "Enter the PC address shown on the agent window, for example 192.168.1.5.")
            }
            return
        }
        val (host, resolvedPort) = parsed
        val trimmedToken = token.trim()
        agentConnectJob?.cancel()
        agentConnectJob = viewModelScope.launch {
            _agent.update { it.copy(isConnecting = true, error = null, notice = null) }
            try {
                val ping = HttpAgentClient(AgentEndpoint(host, resolvedPort, "")).ping()
                if (!ping.isCompatible) {
                    _agent.update {
                        it.copy(
                            isConnecting = false,
                            connected = false,
                            error = incompatibleMessage(ping),
                        )
                    }
                    return@launch
                }
                if (ping.authRequired && trimmedToken.isBlank()) {
                    _agent.update {
                        it.copy(
                            isConnecting = false,
                            connected = false,
                            error = "Enter the pairing token shown on the PC agent window.",
                        )
                    }
                    return@launch
                }
                val client = HttpAgentClient(AgentEndpoint(host, resolvedPort, trimmedToken))
                val response = client.printers()
                val default = defaultPrinterOf(response)
                val selection = resolveSelection(
                    printers = response.printers,
                    default = default,
                    current = "",
                    stored = "",
                )
                val newSettings = AgentSettings(
                    host = host,
                    port = resolvedPort,
                    token = trimmedToken,
                    agentName = name.trim().ifBlank { ping.name },
                    printer = selection,
                )
                // Update state before persisting so the settings collector does not
                // mistake this save for an external pairing change and re-connect.
                _agent.update {
                    it.copy(
                        settings = newSettings,
                        isConnecting = false,
                        connected = true,
                        ping = ping,
                        printers = response.printers,
                        defaultPrinter = default,
                        savedPrinter = response.saved,
                        selectedPrinter = selection,
                        isSavingPrinter = false,
                        error = null,
                        notice = "Connected to ${ping.name.ifBlank { host }}.",
                    )
                }
                settingsRepository.saveAgentSettings(newSettings)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _agent.update {
                    it.copy(
                        isConnecting = false,
                        connected = false,
                        error = error.message ?: "Could not reach the PC agent.",
                    )
                }
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isConnecting = false,
                        connected = false,
                        error = "Could not reach the PC agent: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Re-checks the paired PC agent and refreshes its printer list. */
    fun refreshAgent() {
        val settings = _agent.value.settings
        if (!settings.isPaired) return
        agentConnectJob?.cancel()
        agentConnectJob = viewModelScope.launch {
            _agent.update { it.copy(isConnecting = true, error = null, notice = null) }
            try {
                val client = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token))
                val ping = client.ping()
                if (!ping.isCompatible) {
                    _agent.update {
                        it.copy(
                            isConnecting = false,
                            connected = false,
                            ping = null,
                            error = incompatibleMessage(ping),
                        )
                    }
                    return@launch
                }
                val response = client.printers()
                val default = defaultPrinterOf(response)
                val selection = resolveSelection(
                    printers = response.printers,
                    default = default,
                    current = _agent.value.selectedPrinter,
                    stored = settings.printer,
                )
                _agent.update {
                    it.copy(
                        isConnecting = false,
                        connected = true,
                        ping = ping,
                        printers = response.printers,
                        defaultPrinter = default,
                        savedPrinter = response.saved,
                        selectedPrinter = selection,
                        isSavingPrinter = false,
                        error = null,
                    )
                }
                val stored = _agent.value.settings
                val updated = stored.copy(
                    agentName = ping.name.ifBlank { stored.agentName },
                    printer = selection,
                )
                if (updated != stored) settingsRepository.saveAgentSettings(updated)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _agent.update {
                    it.copy(
                        isConnecting = false,
                        connected = false,
                        error = error.message ?: "Could not reach the PC agent.",
                    )
                }
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isConnecting = false,
                        connected = false,
                        error = "Could not reach the PC agent: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Forgets the saved PC agent pairing and cancels any in-flight work. */
    fun unpairAgent() {
        agentConnectJob?.cancel()
        agentDiscoverJob?.cancel()
        agentPollJob?.cancel()
        _agent.value = AgentUiState(notice = "PC agent disconnected.")
        viewModelScope.launch {
            settingsRepository.saveAgentSettings(AgentSettings())
        }
    }

    fun selectPrinter(name: String) {
        if (_agent.value.printers.none { it.name == name }) return
        _agent.update { it.copy(selectedPrinter = name, error = null) }
        persistAgentPreferences()
    }

    /**
     * Saves [name] (defaults to the selected printer) as the shop default
     * printer on the PC. Jobs sent from the app, the QR intake page and the USB
     * inbox that do not name a printer then print on it automatically.
     */
    fun saveDefaultPrinter(name: String = _agent.value.selectedPrinter) {
        val trimmed = name.trim()
        val snapshot = _agent.value
        val settings = snapshot.settings
        if (trimmed.isBlank()) {
            _agent.update { it.copy(error = "Choose a printer first.") }
            return
        }
        if (snapshot.printers.none { it.name == trimmed }) {
            _agent.update { it.copy(error = "That printer is not available on the PC.") }
            return
        }
        if (!settings.isPaired || snapshot.isSavingPrinter) return
        viewModelScope.launch {
            _agent.update { it.copy(isSavingPrinter = true, error = null, notice = null) }
            try {
                val client = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token))
                val saved = client.setDefaultPrinter(trimmed).ifBlank { trimmed }
                val stored = _agent.value.settings
                val updated = stored.copy(printer = saved)
                _agent.update {
                    it.copy(
                        isSavingPrinter = false,
                        savedPrinter = saved,
                        defaultPrinter = saved,
                        selectedPrinter = saved,
                        settings = updated,
                        error = null,
                        notice = "Saved \"$saved\" as the shop default printer. App, QR and inbox jobs will use it automatically.",
                    )
                }
                if (updated != stored) settingsRepository.saveAgentSettings(updated)
            } catch (cancellation: CancellationException) {
                _agent.update { it.copy(isSavingPrinter = false) }
                throw cancellation
            } catch (error: AgentException) {
                _agent.update {
                    it.copy(
                        isSavingPrinter = false,
                        error = error.message ?: "Could not save the default printer on the PC.",
                    )
                }
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isSavingPrinter = false,
                        error = "Could not save the default printer: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Loads details of the PC agent software (version, size, auto-start state). */
    fun loadSoftware(force: Boolean = false) {
        val snapshot = _agent.value
        val settings = snapshot.settings
        if (!settings.isPaired || snapshot.isSoftwareBusy) return
        if (!force && snapshot.software != null) return
        viewModelScope.launch {
            _agent.update { it.copy(isSoftwareBusy = true) }
            try {
                val info = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token)).software()
                _agent.update { it.copy(isSoftwareBusy = false, software = info) }
            } catch (cancellation: CancellationException) {
                _agent.update { it.copy(isSoftwareBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        error = error.message ?: "Could not read the PC agent software details.",
                    )
                }
            }
        }
    }

    /** Installs/repairs the PC agent on the shop PC: enables auto-start and saves the selected printer. */
    fun installAgentSoftware() {
        val snapshot = _agent.value
        val settings = snapshot.settings
        if (!settings.isPaired || snapshot.isSoftwareBusy) return
        val printer = snapshot.selectedPrinter.ifBlank { settings.printer }
        viewModelScope.launch {
            _agent.update { it.copy(isSoftwareBusy = true, error = null, notice = null) }
            try {
                val client = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token))
                val result = client.installSoftware(printer)
                val stored = _agent.value.settings
                val saved = result.defaultPrinter.ifBlank { printer }
                val updated = stored.copy(printer = saved.ifBlank { stored.printer })
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        software = result.software ?: it.software,
                        savedPrinter = saved.ifBlank { it.savedPrinter },
                        defaultPrinter = saved.ifBlank { it.defaultPrinter },
                        settings = updated,
                        error = null,
                        notice = buildString {
                            append(result.message.ifBlank { "DocStudio PC Agent installed. It will start automatically when the PC logs in." })
                            if (saved.isNotBlank()) append(" Default printer: $saved.")
                        },
                    )
                }
                if (updated != stored) settingsRepository.saveAgentSettings(updated)
            } catch (cancellation: CancellationException) {
                _agent.update { it.copy(isSoftwareBusy = false) }
                throw cancellation
            } catch (error: AgentException) {
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        error = error.message ?: "Could not install the PC agent software.",
                    )
                }
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        error = "Could not install the PC agent software: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Downloads the PC agent executable from the shop PC and opens Android's share sheet. */
    fun shareAgentSoftware() {
        shareOrSaveAgentSoftware(saveToDownloads = false)
    }

    /** Downloads the PC agent executable from the shop PC and saves it to Downloads. */
    fun saveAgentSoftwareToDownloads() {
        shareOrSaveAgentSoftware(saveToDownloads = true)
    }

    private fun shareOrSaveAgentSoftware(saveToDownloads: Boolean) {
        val snapshot = _agent.value
        val settings = snapshot.settings
        if (!settings.isPaired || snapshot.isSoftwareBusy) return
        val fileName = snapshot.software?.fileName?.takeIf { it.isNotBlank() } ?: "docstudio-agent.exe"
        viewModelScope.launch {
            _agent.update { it.copy(isSoftwareBusy = true, error = null, notice = null) }
            try {
                val client = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token))
                val bytes = client.downloadSoftware()
                if (bytes.isEmpty()) throw IllegalStateException("The PC agent sent an empty file.")
                val file = withContext(Dispatchers.IO) { writeSharedSoftware(bytes, fileName) }
                if (saveToDownloads) {
                    val saved = fileSharing.saveToDownloads(file, file.name, "application/octet-stream")
                    _agent.update {
                        it.copy(
                            isSoftwareBusy = false,
                            notice = if (saved != null) {
                                "Saved ${file.name} to ${saved.locationLabel}. Copy it to another shop PC and run it there."
                            } else {
                                null
                            },
                            error = if (saved == null) "Could not save ${file.name} to Downloads." else null,
                        )
                    }
                } else {
                    val shared = fileSharing.shareFiles(
                        files = listOf(file),
                        mimeType = "application/octet-stream",
                        title = file.name,
                        chooserTitle = "Share PC agent",
                    )
                    _agent.update {
                        it.copy(
                            isSoftwareBusy = false,
                            notice = if (shared) {
                                "Choose an app to send ${file.name} to another PC or phone."
                            } else {
                                null
                            },
                            error = if (!shared) "No app was available to share ${file.name}." else null,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                _agent.update { it.copy(isSoftwareBusy = false) }
                throw cancellation
            } catch (error: AgentException) {
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        error = error.message ?: "Could not download the PC agent software.",
                    )
                }
            } catch (error: Exception) {
                _agent.update {
                    it.copy(
                        isSoftwareBusy = false,
                        error = "Could not download the PC agent software: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    private fun writeSharedSoftware(bytes: ByteArray, fileName: String): File {
        // Under <files>/docstudio/** so FileProvider can share it with other apps.
        val dir = File(File(context.filesDir, "docstudio"), "shared").apply { mkdirs() }
        val safeName = fileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(80)
            .ifBlank { "docstudio-agent.exe" }
        val file = File(dir, safeName)
        file.writeBytes(bytes)
        return file
    }

    fun setCopies(copies: Int) {
        if (_agent.value.isSubmitting) return
        _agent.update { it.copy(copies = copies.coerceIn(1, AgentProtocol.MAX_COPIES)) }
    }

    fun setDuplex(duplex: Boolean) {
        if (_agent.value.isSubmitting) return
        _agent.update { it.copy(duplex = duplex) }
    }

    fun setColor(color: Boolean) {
        if (_agent.value.isSubmitting) return
        _agent.update { it.copy(color = color) }
    }

    /** Clears the finished job card and any agent error/notice. */
    fun dismissAgentJob() {
        agentPollJob?.cancel()
        _agent.update { it.copy(activeJob = null, error = null, notice = null) }
    }

    /** Renders the PDF, uploads it to the paired PC agent and polls the job until it finishes. */
    fun printViaAgent() {
        val currentProject = project ?: return
        val state = _ui.value
        val snapshot = _agent.value
        if (state.isPreparingPdf || snapshot.isSubmitting) return
        if (!snapshot.connected || snapshot.selectedPrinter.isBlank()) {
            _agent.update { it.copy(error = "Connect to the PC agent and choose a printer first.") }
            return
        }
        agentPollJob?.cancel()
        viewModelScope.launch {
            _ui.update { it.copy(isPreparingPdf = true, errorMessage = null) }
            _agent.update { it.copy(isSubmitting = true, error = null, notice = null) }
            try {
                val result = preparedResult(currentProject, state.dpi)
                val pdfFile = result.files.first().file
                if (pdfFile.length() > AgentProtocol.MAX_PDF_BYTES) {
                    throw AgentProtocolException("This PDF is larger than the PC agent's 100 MB limit.")
                }
                val bytes = withContext(Dispatchers.IO) { pdfFile.readBytes() }
                val request = AgentPrintRequest(
                    title = currentProject.name,
                    printer = snapshot.selectedPrinter,
                    copies = snapshot.copies,
                    duplex = snapshot.duplex,
                    color = snapshot.color,
                    paper = paperCode(currentProject.pages.first().size),
                    fileName = "${pdfFileName(currentProject.name)}.pdf",
                    source = "mobile",
                )
                val client = HttpAgentClient(
                    AgentEndpoint(snapshot.settings.host, snapshot.settings.port, snapshot.settings.token),
                )
                val job = client.submitJob(request, bytes)
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update { it.copy(isSubmitting = false, activeJob = job) }
                pollAgentJob(job.id)
            } catch (cancellation: CancellationException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update { it.copy(isSubmitting = false) }
                throw cancellation
            } catch (error: ExportException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update {
                    it.copy(
                        isSubmitting = false,
                        error = error.message ?: "Could not prepare the PDF for printing.",
                    )
                }
            } catch (error: OutOfMemoryError) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update {
                    it.copy(
                        isSubmitting = false,
                        error = "Not enough memory at ${state.dpi} DPI. Try 300 DPI.",
                    )
                }
            } catch (error: AgentException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update {
                    it.copy(
                        isSubmitting = false,
                        error = error.message ?: "Could not send the job to the PC agent.",
                    )
                }
            } catch (error: Exception) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _agent.update {
                    it.copy(
                        isSubmitting = false,
                        error = "Could not send the job to the PC agent: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    private fun pollAgentJob(jobId: String) {
        agentPollJob?.cancel()
        val settings = _agent.value.settings
        agentPollJob = viewModelScope.launch {
            val client = HttpAgentClient(AgentEndpoint(settings.host, settings.port, settings.token))
            var failures = 0
            var polls = 0
            while (polls < MAX_POLL_ATTEMPTS) {
                delay(POLL_INTERVAL_MS)
                polls++
                val current = _agent.value.activeJob
                if (current == null || current.id != jobId || current.isTerminal) return@launch
                try {
                    val job = client.job(jobId)
                    failures = 0
                    _agent.update { state ->
                        state.copy(
                            activeJob = job,
                            notice = if (job.status == AgentJobStatus.DONE) {
                                "Printed on ${job.printer.ifBlank { "the PC printer" }}."
                            } else {
                                state.notice
                            },
                            error = when (job.status) {
                                AgentJobStatus.FAILED -> job.error.ifBlank { "The PC could not print this job." }
                                AgentJobStatus.CANCELLED -> "The job was cancelled on the PC."
                                else -> state.error
                            },
                        )
                    }
                    if (job.isTerminal) return@launch
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: AgentException) {
                    failures++
                    if (failures >= MAX_POLL_FAILURES) {
                        _agent.update {
                            it.copy(error = error.message ?: "Lost connection to the PC agent while printing.")
                        }
                        return@launch
                    }
                }
            }
            _agent.update { state ->
                val active = state.activeJob
                if (active != null && active.id == jobId && active.isActive) {
                    state.copy(error = "The PC agent is still printing. Check the PC for the job status.")
                } else {
                    state
                }
            }
        }
    }

    private fun persistAgentPreferences() {
        val state = _agent.value
        if (!state.settings.isPaired) return
        val updated = state.settings.copy(printer = state.selectedPrinter)
        if (updated == state.settings) return
        viewModelScope.launch { settingsRepository.saveAgentSettings(updated) }
    }

    // ------------------------------------------------------------- cloud relay

    /**
     * Pairs with a relay shop: checks the relay, validates the shop id and
     * intake code and stores them only when both are accepted. The intake link
     * printed on a shop's QR poster fills these three values directly.
     */
    fun pairRelay(baseUrlText: String, shopIdText: String, intakeCodeText: String) {
        val base = RelayAddress.normalizeBaseUrl(baseUrlText)
        if (base == null) {
            _relay.update { it.copy(error = "Enter the relay address, for example https://relay.example.com.") }
            return
        }
        val shopId = RelayAddress.normalizeShopId(shopIdText)
        if (shopId == null) {
            _relay.update { it.copy(error = "Enter the 8–32 character shop id from the shop's relay link.") }
            return
        }
        val code = RelayAddress.normalizeIntakeCode(intakeCodeText)
        if (code == null) {
            _relay.update { it.copy(error = "Enter the intake code from the shop's QR link.") }
            return
        }
        relayCheckJob?.cancel()
        relayCheckJob = viewModelScope.launch {
            _relay.update { it.copy(isChecking = true, error = null, notice = null) }
            try {
                val client = HttpRelayClient(base, shopId)
                val ping = client.ping()
                if (!ping.isCompatible) {
                    _relay.update {
                        it.copy(isChecking = false, reachable = false, error = relayIncompatibleMessage(ping))
                    }
                    return@launch
                }
                val intake = client.intake(code)
                val newSettings = RelaySettings(
                    baseUrl = base,
                    shopId = shopId,
                    intakeCode = code,
                    shopName = intake.shop.name.trim(),
                )
                relayPollJob?.cancel()
                relayIdemKey = null
                relayIdemSignature = null
                relayResumeHandled = true
                _relay.value = RelayUiState(
                    settings = newSettings,
                    reachable = true,
                    relayVersion = ping.version,
                    maxUploadBytes = intake.limits.maxBytes,
                    retentionHours = intake.limits.retentionHours,
                    notice = "Paired with ${newSettings.shopName.ifBlank { "the shop" }}.",
                )
                settingsRepository.saveRelaySettings(newSettings)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _relay.update {
                    it.copy(
                        isChecking = false,
                        reachable = false,
                        error = error.message ?: "Could not pair with the relay shop.",
                    )
                }
            } catch (error: Exception) {
                _relay.update {
                    it.copy(
                        isChecking = false,
                        reachable = false,
                        error = "Could not pair with the relay shop: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Re-checks the relay and the shop intake code, and resumes tracking the last job if needed. */
    fun refreshRelay() {
        val settings = _relay.value.settings
        if (!settings.isPaired) return
        relayCheckJob?.cancel()
        relayCheckJob = viewModelScope.launch {
            _relay.update { it.copy(isChecking = true, error = null) }
            try {
                val client = HttpRelayClient(settings.baseUrl, settings.shopId)
                val ping = client.ping()
                if (!ping.isCompatible) {
                    _relay.update {
                        it.copy(isChecking = false, reachable = false, error = relayIncompatibleMessage(ping))
                    }
                    return@launch
                }
                val intake = client.intake(settings.intakeCode)
                val shopName = intake.shop.name.trim()
                _relay.update { state ->
                    val current = state.settings
                    state.copy(
                        isChecking = false,
                        reachable = true,
                        relayVersion = ping.version,
                        maxUploadBytes = intake.limits.maxBytes,
                        retentionHours = intake.limits.retentionHours,
                        settings = if (shopName.isNotBlank() && current.shopName != shopName) {
                            current.copy(shopName = shopName)
                        } else {
                            current
                        },
                    )
                }
                val updated = _relay.value.settings
                if (updated != settings) settingsRepository.saveRelaySettings(updated)
                if (_relay.value.activeJob == null && updated.hasLastJob) {
                    resumeRelayJob(updated.lastJobId, updated.lastReceiptToken)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: AgentException) {
                _relay.update {
                    it.copy(
                        isChecking = false,
                        reachable = false,
                        error = error.message ?: "Could not reach the relay.",
                    )
                }
            } catch (error: Exception) {
                _relay.update {
                    it.copy(
                        isChecking = false,
                        reachable = false,
                        error = "Could not reach the relay: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Forgets the relay shop pairing, the stored receipt and any in-flight work. */
    fun unpairRelay() {
        relayCheckJob?.cancel()
        relayPollJob?.cancel()
        relayIdemKey = null
        relayIdemSignature = null
        relayResumeHandled = false
        _relay.value = RelayUiState(notice = "Cloud relay disconnected.")
        viewModelScope.launch { settingsRepository.saveRelaySettings(RelaySettings()) }
    }

    fun setRelayCopies(copies: Int) {
        if (_relay.value.isSubmitting) return
        _relay.update { it.copy(copies = copies.coerceIn(1, RelayProtocol.MAX_COPIES)) }
    }

    fun setRelayDuplex(duplex: Boolean) {
        if (_relay.value.isSubmitting) return
        _relay.update { it.copy(duplex = duplex) }
    }

    fun setRelayColor(color: Boolean) {
        if (_relay.value.isSubmitting) return
        _relay.update { it.copy(color = color) }
    }

    /** Clears the relay job card and forgets the stored receipt. */
    fun dismissRelayJob() {
        relayPollJob?.cancel()
        _relay.update { it.copy(activeJob = null, receiptToken = "", error = null, notice = null) }
        clearStoredRelayJob()
    }

    /**
     * Renders the PDF at the selected DPI, uploads it to the paired relay shop
     * and tracks the job until it finishes. Retrying the same composed upload
     * after a network error reuses its idempotency key, so the relay never
     * creates a second job for it; a later reprint gets a new key.
     */
    fun printViaRelay() {
        val currentProject = project ?: return
        val state = _ui.value
        val snapshot = _relay.value
        if (state.isPreparingPdf || snapshot.isSubmitting) return
        val settings = snapshot.settings
        if (!settings.isPaired) {
            _relay.update { it.copy(error = "Pair a relay shop first.") }
            return
        }
        val paper = paperCode(currentProject.pages.first().size)
        val title = currentProject.name
        val fileName = "${pdfFileName(currentProject.name)}.pdf"
        val signature = listOf(
            currentProject.id,
            state.dpi.toString(),
            snapshot.copies.toString(),
            snapshot.color.toString(),
            snapshot.duplex.toString(),
            paper,
            title,
        ).joinToString("|")
        if (relayIdemSignature != signature || relayIdemKey == null) {
            relayIdemSignature = signature
            relayIdemKey = RelayProtocol.newIdempotencyKey()
        }
        val idempotencyKey = relayIdemKey ?: RelayProtocol.newIdempotencyKey()
        relayPollJob?.cancel()
        viewModelScope.launch {
            _ui.update { it.copy(isPreparingPdf = true, errorMessage = null) }
            _relay.update { it.copy(isSubmitting = true, error = null, notice = null) }
            try {
                val result = preparedResult(currentProject, state.dpi)
                val pdfFile = result.files.first().file
                val bytes = withContext(Dispatchers.IO) { pdfFile.readBytes() }
                if (bytes.isEmpty()) throw RelayProtocolException("The PDF is empty.")
                if (bytes.size.toLong() > snapshot.maxUploadBytes) {
                    throw RelayProtocolException(
                        "This PDF is larger than the relay's upload limit (${formatLimitBytes(snapshot.maxUploadBytes)}).",
                    )
                }
                val request = AgentPrintRequest(
                    title = title,
                    copies = snapshot.copies,
                    duplex = snapshot.duplex,
                    color = snapshot.color,
                    paper = paper,
                    fileName = fileName,
                    source = RelayProtocol.SOURCE,
                )
                val client = HttpRelayClient(settings.baseUrl, settings.shopId)
                val envelope = client.submitJob(request, bytes, settings.intakeCode, idempotencyKey)
                val job = envelope.job
                // The composed upload reached the relay: a later print is a new job.
                relayIdemKey = null
                relayIdemSignature = null
                _ui.update { it.copy(isPreparingPdf = false) }
                if (job == null) throw RelayProtocolException("The relay did not return the created print job.")
                val dedupeNotice = when {
                    !envelope.deduplicated -> null
                    envelope.reason == "duplicate-pending" ->
                        "This document is already in the shop queue — no duplicate job was created."
                    else -> "Your earlier upload was recovered — no duplicate copy was printed."
                }
                _relay.update {
                    it.copy(
                        isSubmitting = false,
                        reachable = true,
                        activeJob = job,
                        receiptToken = envelope.receiptToken,
                        notice = dedupeNotice,
                        error = null,
                    )
                }
                persistRelayJob(job, envelope.receiptToken)
                if (job.isActive) {
                    pollRelayJob(job.id, envelope.receiptToken)
                } else {
                    applyRelayTerminalCopy(job)
                }
            } catch (cancellation: CancellationException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _relay.update { it.copy(isSubmitting = false) }
                throw cancellation
            } catch (error: ExportException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _relay.update {
                    it.copy(isSubmitting = false, error = error.message ?: "Could not prepare the PDF for printing.")
                }
            } catch (error: OutOfMemoryError) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _relay.update {
                    it.copy(isSubmitting = false, error = "Not enough memory at ${state.dpi} DPI. Try 300 DPI.")
                }
            } catch (error: AgentException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                val unreachable = error is RelayUnreachableException
                _relay.update {
                    it.copy(
                        isSubmitting = false,
                        reachable = if (unreachable) false else it.reachable,
                        error = error.message ?: "Could not send the job to the relay.",
                    )
                }
            } catch (error: Exception) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _relay.update {
                    it.copy(
                        isSubmitting = false,
                        error = "Could not send the job to the relay: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Asks the relay to cancel the active job while it is still queued. */
    fun cancelRelayJob() {
        val state = _relay.value
        val job = state.activeJob ?: return
        val settings = state.settings
        val receipt = state.receiptToken.ifBlank { settings.lastReceiptToken }
        if (!settings.isPaired || receipt.isBlank() || state.isSubmitting) return
        viewModelScope.launch {
            _relay.update { it.copy(isSubmitting = true, error = null, notice = null) }
            try {
                val result = HttpRelayClient(settings.baseUrl, settings.shopId).cancelJob(job.id, receipt)
                if (_relay.value.activeJob?.id != job.id) {
                    _relay.update { it.copy(isSubmitting = false) }
                    return@launch
                }
                if (result.cancelled) {
                    relayPollJob?.cancel()
                    _relay.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = result.job,
                            notice = "Print job cancelled. Nothing will be printed.",
                        )
                    }
                } else if (result.job.isTerminal) {
                    _relay.update { it.copy(isSubmitting = false, activeJob = result.job) }
                    applyRelayTerminalCopy(result.job)
                } else {
                    _relay.update {
                        it.copy(
                            isSubmitting = false,
                            activeJob = result.job,
                            error = result.message.ifBlank { "The document is already printing at the shop." },
                        )
                    }
                    if (relayPollJob?.isActive != true) pollRelayJob(job.id, receipt)
                }
            } catch (cancellation: CancellationException) {
                _relay.update { it.copy(isSubmitting = false) }
                throw cancellation
            } catch (error: AgentException) {
                _relay.update {
                    it.copy(isSubmitting = false, error = error.message ?: "Could not cancel the print job.")
                }
            } catch (error: Exception) {
                _relay.update {
                    it.copy(
                        isSubmitting = false,
                        error = "Could not cancel the print job: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    private fun persistRelayJob(job: RelayJob, receiptToken: String) {
        val current = _relay.value.settings
        val updated = current.copy(
            lastJobId = job.id,
            lastReceiptToken = receiptToken,
            lastJobTitle = job.title,
        )
        _relay.update { it.copy(settings = updated) }
        viewModelScope.launch { settingsRepository.saveRelaySettings(updated) }
    }

    private fun clearStoredRelayJob(expectedJobId: String? = null) {
        val current = _relay.value.settings
        if (!current.hasLastJob) return
        if (expectedJobId != null && current.lastJobId != expectedJobId) return
        val cleared = current.copy(lastJobId = "", lastReceiptToken = "", lastJobTitle = "")
        _relay.update { it.copy(settings = cleared) }
        viewModelScope.launch { settingsRepository.saveRelaySettings(cleared) }
    }

    /**
     * Reopens the saved job receipt after the screen was closed, so the user
     * sees the outcome of their last upload instead of sending it again.
     */
    private fun resumeRelayJob(jobId: String, receiptToken: String) {
        val settings = _relay.value.settings
        if (!settings.isPaired || jobId.isBlank() || receiptToken.isBlank()) return
        relayPollJob?.cancel()
        relayPollJob = viewModelScope.launch {
            try {
                val job = HttpRelayClient(settings.baseUrl, settings.shopId).job(jobId, receiptToken)
                if (_relay.value.settings.lastJobId != jobId) return@launch
                _relay.update {
                    it.copy(
                        activeJob = job,
                        receiptToken = receiptToken,
                        settings = it.settings.copy(lastJobTitle = job.title),
                    )
                }
                if (job.isActive) {
                    startRelayPolling(jobId, receiptToken)
                } else {
                    applyRelayTerminalCopy(job)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: RelayHttpException) {
                if (error.status == 404 && _relay.value.settings.lastJobId == jobId) {
                    _relay.update { it.copy(activeJob = null, receiptToken = "") }
                    clearStoredRelayJob(jobId)
                }
            } catch (_: AgentException) {
                // Offline: keep the stored receipt so the next check can resume it.
            }
        }
    }

    private fun pollRelayJob(jobId: String, receiptToken: String) {
        relayPollJob?.cancel()
        startRelayPolling(jobId, receiptToken)
    }

    private fun startRelayPolling(jobId: String, receiptToken: String) {
        val settings = _relay.value.settings
        relayPollJob = viewModelScope.launch {
            val client = HttpRelayClient(settings.baseUrl, settings.shopId)
            var failures = 0
            var polls = 0
            while (polls < RELAY_MAX_POLL_ATTEMPTS) {
                delay(RELAY_POLL_INTERVAL_MS)
                polls++
                val current = _relay.value.activeJob
                if (current == null || current.id != jobId || current.isTerminal) return@launch
                try {
                    val job = client.job(jobId, receiptToken)
                    failures = 0
                    if (_relay.value.activeJob?.id != jobId) return@launch
                    _relay.update { it.copy(activeJob = job) }
                    applyRelayTerminalCopy(job)
                    if (job.isTerminal) return@launch
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: RelayHttpException) {
                    if (error.status == 404) {
                        if (_relay.value.activeJob?.id == jobId) {
                            _relay.update {
                                it.copy(
                                    activeJob = it.activeJob?.copy(
                                        status = RelayJobStatus.EXPIRED,
                                        error = "No longer on the relay.",
                                    ),
                                    error = "This print job is no longer on the relay. It may have expired after 24 hours.",
                                )
                            }
                            clearStoredRelayJob(jobId)
                        }
                        return@launch
                    }
                    failures++
                    if (failures >= RELAY_MAX_POLL_FAILURES) {
                        _relay.update {
                            it.copy(
                                error = error.message ?: "Lost connection to the relay while tracking the print job.",
                            )
                        }
                        return@launch
                    }
                } catch (error: AgentException) {
                    failures++
                    if (failures >= RELAY_MAX_POLL_FAILURES) {
                        _relay.update {
                            it.copy(
                                error = error.message ?: "Lost connection to the relay while tracking the print job.",
                            )
                        }
                        return@launch
                    }
                }
            }
            _relay.update { state ->
                val active = state.activeJob
                if (active != null && active.id == jobId && active.isActive) {
                    state.copy(error = "The shop has not finished this job yet. Check again in a little while.")
                } else {
                    state
                }
            }
        }
    }

    private fun applyRelayTerminalCopy(job: RelayJob) {
        val shop = _relay.value.shopLabel
        _relay.update { state ->
            if (!job.isTerminal) return@update state
            val error = when (job.status) {
                RelayJobStatus.FAILED -> job.error.ifBlank { "The shop PC could not print this job." }
                RelayJobStatus.CANCELLED -> job.error.ifBlank { "The job was cancelled." }
                RelayJobStatus.EXPIRED -> "This print job expired after 24 hours."
                else -> state.error
            }
            val notice = when (job.status) {
                RelayJobStatus.DONE -> "Printed at $shop. Collect it at the counter."
                else -> null
            }
            state.copy(error = error, notice = notice)
        }
    }

    private fun relayIncompatibleMessage(ping: RelayPing): String =
        "This relay uses protocol ${ping.protocol}, but this app needs protocol ${RelayProtocol.VERSION}. Update the relay or the app."

    // ------------------------------------------------------------- direct IPP

    fun setIppPrinterUri(value: String) {
        _ipp.update { it.copy(printerUri = value, error = null, notice = null) }
    }

    fun setIppCopies(value: Int) {
        _ipp.update { it.copy(copies = value.coerceIn(1, 99)) }
    }

    fun setIppColor(value: Boolean) {
        _ipp.update { it.copy(color = value) }
    }

    fun setIppDuplex(value: Boolean) {
        _ipp.update { it.copy(duplex = value) }
    }

    fun checkIppPrinter() {
        val uri = _ipp.value.printerUri.trim()
        if (uri.isBlank()) {
            _ipp.update { it.copy(error = "Enter the printer IPP address first.") }
            return
        }
        viewModelScope.launch {
            _ipp.update { it.copy(isPrinting = true, error = null, notice = null) }
            try {
                settingsRepository.saveIppPrinterUri(uri)
                val result = IppPrintClient().checkPrinter(uri)
                _ipp.update {
                    if (result.isSuccess) it.copy(isPrinting = false, notice = result.message, error = null)
                    else it.copy(isPrinting = false, error = result.message, notice = null)
                }
            } catch (error: IppPrintException) {
                _ipp.update { it.copy(isPrinting = false, error = error.message ?: "Could not reach printer.") }
            } catch (error: Exception) {
                _ipp.update { it.copy(isPrinting = false, error = "Could not reach printer: ${error.message ?: "unknown error"}") }
            }
        }
    }

    fun printViaIpp() {
        val currentProject = project ?: return
        val state = _ui.value
        val ippState = _ipp.value
        if (state.isPreparingPdf || ippState.isPrinting) return
        val uri = ippState.printerUri.trim()
        if (uri.isBlank()) {
            _ipp.update { it.copy(error = "Enter the printer IPP address, for example ipp://192.168.1.50/ipp/print.") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(isPreparingPdf = true, errorMessage = null) }
            _ipp.update { it.copy(isPrinting = true, error = null, notice = null) }
            try {
                settingsRepository.saveIppPrinterUri(uri)
                val result = preparedResult(currentProject, state.dpi)
                val pdfFile = result.files.first().file
                val bytes = withContext(Dispatchers.IO) { pdfFile.readBytes() }
                val response = IppPrintClient().print(
                    IppPrintClient.Request(
                        printerUri = uri,
                        pdf = bytes,
                        jobName = currentProject.name,
                        copies = ippState.copies.coerceIn(1, 99),
                        color = ippState.color,
                        duplex = ippState.duplex,
                    ),
                )
                _ui.update { it.copy(isPreparingPdf = false) }
                if (response.isSuccess) {
                    _ipp.update { it.copy(isPrinting = false, notice = "Print job sent to the Wi-Fi printer.") }
                } else {
                    _ipp.update { it.copy(isPrinting = false, error = response.message) }
                }
            } catch (cancellation: CancellationException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _ipp.update { it.copy(isPrinting = false) }
                throw cancellation
            } catch (error: IppPrintException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _ipp.update { it.copy(isPrinting = false, error = error.message ?: "Could not print via IPP.") }
            } catch (error: ExportException) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _ipp.update { it.copy(isPrinting = false, error = error.message ?: "Could not prepare the PDF.") }
            } catch (error: Exception) {
                _ui.update { it.copy(isPreparingPdf = false) }
                _ipp.update { it.copy(isPrinting = false, error = "Could not print via IPP: ${error.message ?: "unknown error"}") }
            }
        }
    }

    private fun incompatibleMessage(ping: AgentPing): String =
        "This PC agent uses protocol ${ping.protocol}, but this app needs protocol ${AgentProtocol.VERSION}. Update the agent on your PC."

    override fun onCleared() {
        agentConnectJob?.cancel()
        agentDiscoverJob?.cancel()
        agentPollJob?.cancel()
        relayCheckJob?.cancel()
        relayPollJob?.cancel()
        _ui.value.previews.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
        super.onCleared()
    }

    private companion object {
        const val PREVIEW_WIDTH_PX = 620
        const val POLL_INTERVAL_MS = 800L
        const val MAX_POLL_ATTEMPTS = 450
        const val MAX_POLL_FAILURES = 3
        const val RELAY_POLL_INTERVAL_MS = 1_200L
        const val RELAY_MAX_POLL_ATTEMPTS = 450
        const val RELAY_MAX_POLL_FAILURES = 3
    }
}

/** Human readable byte limit, e.g. "25 MB" or "256 KB". */
internal fun formatLimitBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes bytes"
}

/** Human readable paper summary, e.g. "A4 · portrait". */
internal fun formatPaper(size: PageSize): String {
    val orientation = if (size.isLandscape) "landscape" else "portrait"
    return "${paperCode(size)} · $orientation"
}

/** Paper code sent to the PC agent, e.g. "A4", "Letter" or "Custom". */
internal fun paperCode(size: PageSize): String {
    val preset = PaperPreset.entries.firstOrNull { preset ->
        val a = size.portrait()
        val b = preset.pageSize.portrait()
        kotlin.math.abs(a.widthMm - b.widthMm) < 0.6 && kotlin.math.abs(a.heightMm - b.heightMm) < 0.6
    }
    return when (preset) {
        PaperPreset.A3 -> "A3"
        PaperPreset.A4 -> "A4"
        PaperPreset.A5 -> "A5"
        PaperPreset.LETTER -> "Letter"
        PaperPreset.LEGAL -> "Legal"
        null -> "Custom"
    }
}

private fun defaultPrinterOf(response: AgentPrintersResponse): String {
    val declared = response.preferredName.trim()
    if (declared.isNotEmpty()) return declared
    val flagged = response.printers.firstOrNull { it.isDefault }?.name
    return flagged ?: response.printers.firstOrNull()?.name.orEmpty()
}

private fun resolveSelection(
    printers: List<AgentPrinter>,
    default: String,
    current: String,
    stored: String,
): String {
    val names = printers.map { it.name }
    return listOf(current, stored, default).firstOrNull { it.isNotBlank() && it in names }
        ?: names.firstOrNull().orEmpty()
}

/** Makes a project name safe to use as the PDF file name sent to the PC agent. */
private fun pdfFileName(name: String): String {
    val cleaned = name.trim()
        .map { ch -> if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == ' ') ch else '_' }
        .joinToString("")
        .trim()
        .trim('_')
    return cleaned.ifBlank { "document" }.take(80)
}
