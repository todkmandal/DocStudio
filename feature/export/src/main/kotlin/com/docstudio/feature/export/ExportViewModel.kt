package com.docstudio.feature.export

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.database.ProjectDraftCache
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.model.Project
import com.docstudio.core.print.FileSharing
import com.docstudio.core.rendering.DocumentExporter
import com.docstudio.core.rendering.ExportDefaults
import com.docstudio.core.rendering.ExportException
import com.docstudio.core.rendering.ExportFormat
import com.docstudio.core.rendering.ExportRequest
import com.docstudio.core.rendering.ExportResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

enum class ExportLoadState { LOADING, CONTENT, ERROR }

enum class PageSelection { ALL, CURRENT, RANGE }

/** Parses a 1-based page range like "1-3,5" into 0-based indices, or null when invalid. */
fun parsePageRange(text: String, pageCount: Int): List<Int>? {
    if (pageCount <= 0) return null
    val result = mutableListOf<Int>()
    for (rawPart in text.split(',')) {
        val part = rawPart.trim()
        if (part.isEmpty()) return null
        val dash = part.indexOf('-')
        if (dash >= 0) {
            val start = part.substring(0, dash).trim().toIntOrNull() ?: return null
            val end = part.substring(dash + 1).trim().toIntOrNull() ?: return null
            if (start < 1 || end < start || end > pageCount) return null
            for (page in start..end) {
                val index = page - 1
                if (index !in result) result += index
            }
        } else {
            val page = part.toIntOrNull() ?: return null
            if (page < 1 || page > pageCount) return null
            val index = page - 1
            if (index !in result) result += index
        }
    }
    return result.ifEmpty { null }
}

data class ExportUiState(
    val loadState: ExportLoadState = ExportLoadState.LOADING,
    val projectName: String = "",
    val pageCount: Int = 1,
    val currentPageIndex: Int = 0,
    val format: ExportFormat = ExportFormat.PDF,
    val dpi: Int = ExportDefaults.DEFAULT_DPI,
    val targetKbText: String = "",
    val targetSizeUnit: String = "KB",
    val pageRangeText: String = "",
    val selection: PageSelection = PageSelection.ALL,
    val isExporting: Boolean = false,
    val isSaving: Boolean = false,
    val result: ExportResult? = null,
    val savedNames: List<String> = emptyList(),
    val errorMessage: String? = null,
    val loadError: String? = null,
)

@HiltViewModel
class ExportViewModel @Inject constructor(
    private val projectRepository: ProjectRepository,
    private val draftCache: ProjectDraftCache,
    private val exporter: DocumentExporter,
    private val fileSharing: FileSharing,
) : ViewModel() {

    private val _ui = MutableStateFlow(ExportUiState())
    val ui: StateFlow<ExportUiState> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var project: Project? = null
    private var loadedKey: Pair<String, Int>? = null

    fun load(projectId: String, pageIndex: Int) {
        val key = projectId to pageIndex
        if (loadedKey == key && _ui.value.loadState != ExportLoadState.ERROR) return
        loadedKey = key
        _ui.value = ExportUiState(loadState = ExportLoadState.LOADING, currentPageIndex = pageIndex)
        viewModelScope.launch {
            val loaded = draftCache.get(projectId) ?: projectRepository.getProject(projectId)?.project
            if (loaded == null) {
                _ui.value = ExportUiState(
                    loadState = ExportLoadState.ERROR,
                    loadError = "This project is no longer available. Projects are deleted automatically after 24 hours.",
                )
                return@launch
            }
            project = loaded
            val clamped = pageIndex.coerceIn(0, loaded.pages.lastIndex)
            _ui.update {
                it.copy(
                    loadState = ExportLoadState.CONTENT,
                    projectName = loaded.name,
                    pageCount = loaded.pages.size,
                    currentPageIndex = clamped,
                    selection = if (loaded.pages.size > 1) PageSelection.ALL else PageSelection.CURRENT,
                )
            }
        }
    }

    fun setFormat(format: ExportFormat) = updateOption { it.copy(format = format) }

    fun setDpi(dpi: Int) {
        if (dpi !in ExportDefaults.DPI_OPTIONS) return
        updateOption { it.copy(dpi = dpi) }
    }

    fun setTargetKbText(raw: String) = updateOption {
        it.copy(targetKbText = raw.filter { ch -> ch.isDigit() || ch == '.' }.take(8))
    }

    fun setTargetSizeUnit(unit: String) = updateOption {
        it.copy(targetSizeUnit = if (unit == "MB") "MB" else "KB")
    }

    fun setPageRangeText(raw: String) = updateOption {
        it.copy(pageRangeText = raw.filter { ch -> ch.isDigit() || ch == ',' || ch == '-' || ch == ' ' }.take(40))
    }

    fun setSelection(selection: PageSelection) = updateOption { it.copy(selection = selection) }

    private fun updateOption(transform: (ExportUiState) -> ExportUiState) {
        if (_ui.value.isExporting || _ui.value.isSaving) return
        _ui.update { state ->
            transform(state).copy(result = null, savedNames = emptyList(), errorMessage = null)
        }
    }

    fun dismissError() {
        _ui.update { it.copy(errorMessage = null) }
    }

    fun export() {
        val state = _ui.value
        val currentProject = project ?: return
        if (state.isExporting || state.isSaving) return
        val targetValue = state.targetKbText.trim().replace(',', '.').toDoubleOrNull()
        val targetKb = targetValue?.let { value ->
            (value * if (state.targetSizeUnit == "MB") 1024.0 else 1.0).roundToInt()
        }
        if (state.targetKbText.isNotBlank() && (targetKb == null || targetKb <= 0)) {
            _ui.update { it.copy(errorMessage = "Enter a target size greater than 0 (KB ya MB), or leave it empty.") }
            return
        }
        val pageIndices = when (state.selection) {
            PageSelection.ALL -> null
            PageSelection.CURRENT -> listOf(state.currentPageIndex.coerceIn(0, currentProject.pages.lastIndex))
            PageSelection.RANGE -> {
                val parsed = parsePageRange(state.pageRangeText, currentProject.pages.size)
                if (parsed == null) {
                    _ui.update { it.copy(errorMessage = "Page range galat hai. E.g. 1-3,5 likho (pages 1 se ${currentProject.pages.size} tak).") }
                    return
                }
                parsed
            }
        }
        _ui.update {
            it.copy(
                isExporting = true,
                errorMessage = null,
                result = null,
                savedNames = emptyList(),
            )
        }
        viewModelScope.launch {
            try {
                val result = exporter.export(
                    currentProject,
                    ExportRequest(
                        format = state.format,
                        dpi = state.dpi,
                        targetKb = targetKb,
                        pageIndices = pageIndices,
                    ),
                )
                _ui.update { it.copy(isExporting = false, result = result) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: ExportException) {
                _ui.update {
                    it.copy(isExporting = false, errorMessage = error.message ?: "Export failed")
                }
            } catch (error: OutOfMemoryError) {
                _ui.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Not enough memory for this export. Try a lower DPI.",
                    )
                }
            } catch (error: Exception) {
                _ui.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = "Export failed: ${error.message ?: error.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun shareResult() {
        val result = _ui.value.result ?: return
        val files = result.files.map { it.file }
        val title = "${result.projectName} (${result.format.displayName})"
        val started = fileSharing.shareFiles(
            files = files,
            mimeType = result.mimeType,
            title = title,
            chooserTitle = "Share ${result.format.displayName}",
        )
        if (!started) _messages.tryEmit("No app is available to share this file.")
    }

    fun saveResult() {
        val result = _ui.value.result ?: return
        if (_ui.value.isSaving) return
        _ui.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            try {
                val results = mutableListOf<com.docstudio.core.print.SavedDownload>()
                for (exported in result.files) {
                    fileSharing.saveToDownloads(exported.file, exported.file.name, exported.mimeType)?.let { results += it }
                }
                val saved = results.map { it.displayName }
                if (saved.isEmpty()) {
                    _ui.update { it.copy(isSaving = false) }
                    _messages.tryEmit("Could not save to Downloads on this device.")
                } else {
                    _ui.update { it.copy(isSaving = false, savedNames = saved) }
                    val where = results.first().locationLabel.substringBeforeLast('/')
                    val label = if (saved.size == 1) saved.first() else "${saved.size} files"
                    _messages.tryEmit("Saved $label to $where")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _ui.update { it.copy(isSaving = false) }
                _messages.tryEmit("Could not save to Downloads on this device.")
            }
        }
    }
}
