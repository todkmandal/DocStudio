package com.docstudio.feature.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.common.coroutines.ApplicationScope
import com.docstudio.core.common.coroutines.DefaultDispatcher
import com.docstudio.core.database.ProjectDraftCache
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.files.AssetStore
import com.docstudio.core.files.ProjectFiles
import com.docstudio.core.files.StoredAsset
import com.docstudio.core.image.ImageLoader
import com.docstudio.core.image.QrCodeGenerator
import com.docstudio.core.model.CropRect
import com.docstudio.core.model.ImageAdjustments
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.InkLayer
import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.NormalizedPoint
import com.docstudio.core.model.Page
import com.docstudio.core.model.PagePoint
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.PageSlot
import com.docstudio.core.model.PaperPreset
import com.docstudio.core.model.PerspectiveQuad
import com.docstudio.core.model.Project
import com.docstudio.core.model.ShapeKind
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.FontFamily
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer
import com.docstudio.core.model.addPage
import com.docstudio.core.model.centerCropToAspect
import com.docstudio.core.model.containsPagePoint
import com.docstudio.core.model.containWithin
import com.docstudio.core.model.deletePage
import com.docstudio.core.model.duplicatePage
import com.docstudio.core.model.movePage
import com.docstudio.core.model.newDocumentId
import com.docstudio.core.model.rotateSource
import com.docstudio.core.model.templateSlots
import com.docstudio.core.model.updatePage
import com.docstudio.core.rendering.DocumentRenderer
import com.docstudio.core.templates.withoutTemplateGuides
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class EditorLoadState { LOADING, CONTENT, ERROR }

enum class EditorMode { SELECT, CROP, PERSPECTIVE, DRAW }

enum class EditorPanel { ADD, ADJUST, ROTATE, BACKGROUND, LAYERS, PAGE }

data class EditorUiState(
    val loadState: EditorLoadState = EditorLoadState.LOADING,
    val projectId: String = "",
    val projectName: String = "",
    val pageIndex: Int = 0,
    val pageCount: Int = 1,
    val page: Page? = null,
    val preview: Bitmap? = null,
    val isRenderingPreview: Boolean = false,
    val selectedLayerId: String? = null,
    val mode: EditorMode = EditorMode.SELECT,
    val panel: EditorPanel? = null,
    val perspectiveDraft: PerspectiveQuad? = null,
    /** Crop-mode pinch zoom (1 = whole page) and pan in millimetres. */
    val cropZoom: Float = 1f,
    val cropPanX: Float = 0f,
    val cropPanY: Float = 0f,
    val undoCount: Int = 0,
    val redoCount: Int = 0,
    val isSaving: Boolean = false,
    val isBusy: Boolean = false,
    val drawColorArgb: Int = 0xFF111827.toInt(),
    val drawWidthMm: Double = 1.2,
    val errorMessage: String? = null,
    /** When true, editing any photo in a template frame updates every linked frame. */
    val autoSyncTemplateSlots: Boolean = true,
) {
    val canUndo: Boolean get() = undoCount > 0
    val canRedo: Boolean get() = redoCount > 0

    val selectedLayer: Layer?
        get() = selectedLayerId?.let { id -> page?.layers?.firstOrNull { it.id == id } }

    val templateSlots: List<PageSlot>
        get() = page?.templateSlots().orEmpty()
}

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val projectRepository: ProjectRepository,
    private val draftCache: ProjectDraftCache,
    private val assetStore: AssetStore,
    private val projectFiles: ProjectFiles,
    private val renderer: DocumentRenderer,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val appScope: CoroutineScope,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val settingsRepository: com.docstudio.core.datastore.SettingsRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(EditorUiState())
    val ui: StateFlow<EditorUiState> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var project: Project? = null
    private var loadedProjectId: String? = null
    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var transactionSnapshot: Project? = null
    private var persistJob: Job? = null
    private var previewJob: Job? = null

    fun showMessage(message: String) {
        _messages.tryEmit(message)
    }

    private fun notify(message: String) {
        _messages.tryEmit(message)
    }

    // ---------------------------------------------------------------- loading

    fun load(projectId: String, initialPageIndex: Int = 0) {
        if (loadedProjectId == projectId && _ui.value.loadState != EditorLoadState.ERROR) return
        loadedProjectId = projectId
        _ui.value = EditorUiState(
            loadState = EditorLoadState.LOADING,
            projectId = projectId,
            pageIndex = initialPageIndex.coerceAtLeast(0),
        )
        viewModelScope.launch {
            val details = projectRepository.getProject(projectId)
            if (details == null) {
                _ui.value = EditorUiState(
                    loadState = EditorLoadState.ERROR,
                    projectId = projectId,
                    errorMessage = "This project is no longer available. Projects are deleted automatically after 24 hours.",
                )
                return@launch
            }
            val loaded = draftCache.get(projectId) ?: details.project
            draftCache.put(loaded)
            val pageIndex = initialPageIndex.coerceIn(0, loaded.pages.lastIndex)
            project = loaded
            undoStack.clear()
            redoStack.clear()
            transactionSnapshot = null
            _ui.value = EditorUiState(
                loadState = EditorLoadState.CONTENT,
                projectId = projectId,
                projectName = loaded.name,
                pageIndex = pageIndex,
                pageCount = loaded.pages.size,
                page = loaded.pages[pageIndex],
            )
            schedulePreview(loaded, EditorMode.SELECT, null, pageIndex)
        }
    }

    /**
     * Commits any open transient edit and saves immediately (skipping the
     * autosave debounce). Call before navigating to export or print preview.
     */
    fun flushPendingEdits() {
        finishTransaction()
        val current = project ?: return
        draftCache.put(current)
        persistJob?.cancel()
        persistJob = appScope.launch {
            try {
                projectRepository.saveProject(current)
                if (isActive) _ui.update { it.copy(isSaving = false) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (isActive) _ui.update { it.copy(isSaving = false) }
            }
        }
    }

    // ------------------------------------------------------------- core edits

    private fun pageIndexOf(proj: Project): Int =
        _ui.value.pageIndex.coerceIn(0, proj.pages.lastIndex)

    private fun applyProject(newProject: Project, persist: Boolean, renderPreview: Boolean) {
        draftCache.put(newProject)
        val state = _ui.value
        val pageIndex = state.pageIndex.coerceIn(0, newProject.pages.lastIndex)
        val page = newProject.pages[pageIndex]
        var selectedId = state.selectedLayerId?.takeIf { id -> page.layers.any { it.id == id } }
        var mode = state.mode
        var panel = state.panel
        var draft = state.perspectiveDraft
        if (selectedId == null) {
            if (mode == EditorMode.CROP || mode == EditorMode.PERSPECTIVE) {
                mode = EditorMode.SELECT
                draft = null
            }
            if (panel == EditorPanel.ADJUST || panel == EditorPanel.BACKGROUND || panel == EditorPanel.ROTATE) {
                panel = null
            }
        }
        if (mode == EditorMode.CROP || mode == EditorMode.PERSPECTIVE) {
            val layer = page.layers.firstOrNull { it.id == selectedId }
            if (layer !is ImageLayer) {
                mode = EditorMode.SELECT
                draft = null
            }
        }
        _ui.value = state.copy(
            projectName = newProject.name,
            pageIndex = pageIndex,
            pageCount = newProject.pages.size,
            page = page,
            selectedLayerId = selectedId,
            mode = mode,
            panel = panel,
            perspectiveDraft = draft,
            undoCount = undoStack.size,
            redoCount = redoStack.size,
        )
        if (persist) schedulePersist(newProject)
        if (renderPreview) schedulePreview(newProject, mode, selectedId, pageIndex)
    }

    private fun pushUndo(snapshot: Project) {
        undoStack.addLast(snapshot)
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        redoStack.clear()
    }

    /** Applies a single undoable change and persists it. */
    private fun commit(transform: (Project) -> Project): Boolean {
        finishTransaction()
        val current = project ?: return false
        val next = transform(current)
        if (next == current) return false
        pushUndo(current)
        project = next
        applyProject(next, persist = true, renderPreview = true)
        return true
    }

    /** Applies a live (undo-coalesced) change; committed as one undo step by [finishTransaction]. */
    private fun editTransient(transform: (Project) -> Project): Boolean {
        val current = project ?: return false
        if (transactionSnapshot == null) transactionSnapshot = current
        val next = transform(current)
        if (next == current) return false
        project = next
        applyProject(next, persist = false, renderPreview = true)
        return true
    }

    /** Closes the current transient edit, pushing one undo entry and saving. */
    fun commitEdit() = finishTransaction()

    private fun finishTransaction() {
        val snapshot = transactionSnapshot ?: return
        transactionSnapshot = null
        val current = project ?: return
        if (current == snapshot) return
        pushUndo(snapshot)
        _ui.update { it.copy(undoCount = undoStack.size, redoCount = redoStack.size) }
        schedulePersist(current)
    }

    private fun discardTransaction() {
        val snapshot = transactionSnapshot ?: return
        transactionSnapshot = null
        if (project == snapshot) return
        project = snapshot
        applyProject(snapshot, persist = false, renderPreview = true)
    }

    private fun schedulePersist(projectToSave: Project) {
        persistJob?.cancel()
        _ui.update { it.copy(isSaving = true) }
        persistJob = appScope.launch {
            try {
                delay(PERSIST_DEBOUNCE_MS)
                projectRepository.saveProject(projectToSave)
                if (isActive) _ui.update { it.copy(isSaving = false) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (isActive) {
                    _ui.update { it.copy(isSaving = false) }
                    notify("Could not save changes on this device")
                }
            }
        }
    }

    private fun previewPage(page: Page, mode: EditorMode, selectedId: String?): Page {
        if (mode != EditorMode.CROP && mode != EditorMode.PERSPECTIVE) return page
        val layer = page.layers.firstOrNull { it.id == selectedId } as? ImageLayer ?: return page
        val previewLayer = when (mode) {
            EditorMode.CROP -> layer.copy(crop = CropRect.FULL)
            EditorMode.PERSPECTIVE -> layer.copy(perspective = null, crop = CropRect.FULL)
            else -> layer
        }
        return page.copy(layers = page.layers.map { if (it.id == layer.id) previewLayer else it })
    }

    private fun schedulePreview(projectToRender: Project, mode: EditorMode, selectedId: String?, pageIndex: Int) {
        previewJob?.cancel()
        _ui.update { it.copy(isRenderingPreview = true) }
        previewJob = viewModelScope.launch {
            try {
                delay(PREVIEW_DEBOUNCE_MS)
                val page = projectToRender.pages.getOrNull(pageIndex) ?: return@launch
                val toRender = previewPage(page, mode, selectedId)
                val bitmap = withContext(defaultDispatcher) {
                    renderer.renderPreview(toRender, projectToRender.id, PREVIEW_WIDTH_PX)
                }
                if (!isActive) return@launch
                _ui.update { state ->
                    if (state.pageIndex == pageIndex && state.loadState == EditorLoadState.CONTENT) {
                        state.copy(preview = bitmap, isRenderingPreview = false)
                    } else {
                        state
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (isActive) _ui.update { it.copy(isRenderingPreview = false) }
            } catch (_: OutOfMemoryError) {
                if (isActive) _ui.update { it.copy(isRenderingPreview = false) }
            }
        }
    }

    fun undo() {
        finishTransaction()
        val current = project ?: return
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(current)
        resetModesForHistory()
        project = previous
        applyProject(previous, persist = true, renderPreview = true)
    }

    fun redo() {
        finishTransaction()
        val current = project ?: return
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(current)
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        resetModesForHistory()
        project = next
        applyProject(next, persist = true, renderPreview = true)
    }

    private fun resetModesForHistory() {
        transactionSnapshot = null
        _ui.update { it.copy(mode = EditorMode.SELECT, panel = null, perspectiveDraft = null) }
    }

    // -------------------------------------------------------------- selection

    fun layerAt(xMm: Double, yMm: Double): String? {
        val page = _ui.value.page ?: return null
        return page.layers.asReversed().firstOrNull { layer ->
            layer.visible && layer.transform.containsPagePoint(xMm, yMm)
        }?.id
    }

    fun selectLayerAt(xMm: Double, yMm: Double): String? {
        val id = layerAt(xMm, yMm)
        if (_ui.value.mode != EditorMode.SELECT) return id
        finishTransaction()
        val state = _ui.value
        val keepPanel = state.panel == EditorPanel.LAYERS
        _ui.update {
            it.copy(
                selectedLayerId = id,
                panel = if (keepPanel) it.panel else null,
            )
        }
        return id
    }

    fun selectLayer(layerId: String) {
        if (_ui.value.selectedLayerId == layerId) return
        finishTransaction()
        _ui.update { it.copy(selectedLayerId = layerId, mode = EditorMode.SELECT, perspectiveDraft = null) }
    }

    fun clearSelection() {
        finishTransaction()
        _ui.update { state ->
            state.copy(
                selectedLayerId = null,
                panel = if (state.panel == EditorPanel.LAYERS || state.panel == EditorPanel.ADD || state.panel == EditorPanel.PAGE) {
                    state.panel
                } else {
                    null
                },
            )
        }
    }

    fun moveLayerBy(layerId: String, dxMm: Double, dyMm: Double) {
        if (abs(dxMm) < 0.01 && abs(dyMm) < 0.01) return
        val page = _ui.value.page ?: return
        // Transient so a whole drag gesture becomes one undo step; the screen
        // calls commitEdit() when the finger lifts.
        editTransient { proj ->
            proj.replaceLayer(pageIndexOf(proj), layerId) { layer ->
                val t = layer.transform
                val newX = (t.xMm + dxMm).coerceIn(-t.widthMm * 0.8, page.size.widthMm - t.widthMm * 0.2)
                val newY = (t.yMm + dyMm).coerceIn(-t.heightMm * 0.8, page.size.heightMm - t.heightMm * 0.2)
                if (newX == t.xMm && newY == t.yMm) layer
                else layer.withTransform(t.copy(xMm = newX, yMm = newY))
            }
        }
    }

    // ------------------------------------------------------------------ panels

    fun openAddPanel() {
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.ADD, mode = EditorMode.SELECT, perspectiveDraft = null) }
    }

    fun openLayersPanel() {
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.LAYERS, mode = EditorMode.SELECT, perspectiveDraft = null) }
    }

    fun openPagePanel() {
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.PAGE, mode = EditorMode.SELECT, perspectiveDraft = null) }
    }

    fun openAdjustPanel() {
        if (_ui.value.selectedLayer == null) {
            notify("Select a layer first, then tap Adjust.")
            return
        }
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.ADJUST) }
    }

    fun openRotatePanel() {
        if (selectedImageLayer() == null) {
            notify("Select an image layer to rotate.")
            return
        }
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.ROTATE) }
    }

    fun openBackgroundPanel() {
        if (selectedImageLayer() == null) {
            notify("Select an image layer to change its background.")
            return
        }
        finishTransaction()
        _ui.update { it.copy(panel = EditorPanel.BACKGROUND) }
    }

    fun closePanel() {
        finishTransaction()
        _ui.update { it.copy(panel = null) }
    }

    // ------------------------------------------------------------ add content

    private fun addLayerAndSelect(layer: Layer) {
        val pageIdx = _ui.value.pageIndex
        _ui.update {
            it.copy(
                selectedLayerId = layer.id,
                mode = EditorMode.SELECT,
                panel = null,
                perspectiveDraft = null,
            )
        }
        val added = commit { proj ->
            proj.updatePage(pageIdx) { page -> page.copy(layers = page.layers + layer) }
        }
        if (!added) {
            _ui.update { it.copy(selectedLayerId = null) }
        }
    }

    fun addImageFromUri(uri: Uri) {
        importImage { pid -> assetStore.importFromUri(pid, uri) }
    }

    /** Replaces the photo inside one template frame, leaving all other frames untouched. */
    fun replaceSlotPhotoFromUri(uri: Uri, layerId: String) {
        importImage(replaceLayerId = layerId) { pid -> assetStore.importFromUri(pid, uri) }
    }

    /**
     * Imports a PDF (every page becomes an editable page right after the
     * current one — merging) or an Office document (converted to PDF by the
     * paired PC agent first). Pages can then be rearranged, duplicated,
     * deleted or split on export from the Pages panel.
     */
    fun importDocumentFromUri(uri: Uri) {
        val state = _ui.value
        if (state.loadState != EditorLoadState.CONTENT || state.projectId.isBlank()) return
        if (state.isBusy) return
        _ui.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                val name = queryDisplayName(uri) ?: "document"
                val bytes = withContext(defaultDispatcher) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } ?: throw IllegalStateException("File padh nahi paye.")
                if (bytes.size > 50 * 1024 * 1024) {
                    notify("File bahut badi hai (50 MB se kam bhejo).")
                    return@launch
                }
                val ext = name.substringAfterLast('.', "").lowercase()
                val isPdf = ext == "pdf" ||
                    (bytes.size > 4 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte())
                if (!isPdf && ext !in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf")) {
                    notify("Ye file type (${ext.ifBlank { "?" }}) support nahi hai. PDF ya Office document (doc/docx/xls/xlsx/ppt/pptx) bhejo.")
                    return@launch
                }
                val pdfBytes: ByteArray? = if (isPdf) {
                    bytes
                } else {
                    val agent = settingsRepository.agentSettings.first()
                    if (!agent.isPaired) {
                        notify("Doc file ko PDF me badalne ke liye pehle PC agent connect karo (Shop setup). PDF file seedha import ho jayegi.")
                        null
                    } else {
                        val client = com.docstudio.core.agent.HttpAgentClient(
                            com.docstudio.core.agent.AgentEndpoint(
                                agent.host,
                                agent.port.takeIf { it > 0 } ?: com.docstudio.core.agent.AgentProtocol.DEFAULT_PORT,
                                agent.token,
                            ),
                        )
                        client.convertOfficeToPdf(name, bytes).bytes
                    }
                }
                if (pdfBytes != null) {
                    val baseName = name.substringBeforeLast('.', "document")
                    importPdfBytes(pdfBytes, baseName)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: OutOfMemoryError) {
                notify("Ye document bahut bada hai. Chhoti file try karo.")
            } catch (error: Exception) {
                val message = error.message ?: ""
                notify(
                    if (message.contains("password", ignoreCase = true)) {
                        "PDF password-protected hai — pehle password hata kar bhejo."
                    } else {
                        "Document import fail: ${message.ifBlank { "unknown error" }}"
                    },
                )
            } finally {
                _ui.update { it.copy(isBusy = false) }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private suspend fun importPdfBytes(pdfBytes: ByteArray, baseName: String) {
        val pid = _ui.value.projectId
        if (pid.isBlank()) return
        val pages = withContext(defaultDispatcher) { renderPdfPages(pdfBytes, pid, baseName) }
        if (pages.isEmpty()) {
            notify("PDF se koi page nahi mila.")
            return
        }
        val current = project ?: return
        val insertAt = (_ui.value.pageIndex + 1).coerceAtMost(current.pages.size)
        val firstLayerId = (pages.first().layers.firstOrNull() as? ImageLayer)?.id
        val inserted = commit { proj ->
            val merged = proj.pages.toMutableList()
            merged.addAll(insertAt.coerceAtMost(merged.size), pages)
            proj.copy(pages = merged)
        }
        if (inserted) {
            selectPage(insertAt)
            firstLayerId?.let { id -> _ui.update { it.copy(selectedLayerId = id) } }
            notify(
                "${pages.size} page(s) merge ho gaye. Pages panel se order badlo, " +
                    "duplicate/delete karo, aur Export me page range se split karo.",
            )
        }
    }

    private suspend fun renderPdfPages(pdfBytes: ByteArray, projectId: String, baseName: String): List<com.docstudio.core.model.Page> {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val safeBase = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(24).ifBlank { "document" }
        val result = mutableListOf<com.docstudio.core.model.Page>()
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(java.io.ByteArrayInputStream(pdfBytes)).use { doc ->
            val renderer = com.tom_roush.pdfbox.rendering.PDFRenderer(doc)
            val count = minOf(doc.numberOfPages, 60)
            for (index in 0 until count) {
                val pageBox = doc.getPage(index).mediaBox
                val rotation = doc.getPage(index).rotation
                var widthMm = pageBox.width.toDouble() * 25.4 / 72.0
                var heightMm = pageBox.height.toDouble() * 25.4 / 72.0
                if (rotation % 180 != 0) {
                    val swap = widthMm
                    widthMm = heightMm
                    heightMm = swap
                }
                widthMm = widthMm.coerceIn(20.0, 2000.0)
                heightMm = heightMm.coerceIn(20.0, 2000.0)
                val maxSide = maxOf(pageBox.width.toDouble(), pageBox.height.toDouble()).coerceAtLeast(1.0)
                val scale = (2000.0 / maxSide).coerceIn(0.5, 2.1).toFloat()
                val bitmap = renderer.renderImage(index, scale)
                try {
                    val out = java.io.ByteArrayOutputStream()
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
                    val stored = assetStore.storeBytes(
                        projectId,
                        out.toByteArray(),
                        "pdf-$safeBase-$index.jpg",
                        "image/jpeg",
                    )
                    val layer = ImageLayer(
                        name = "Page ${index + 1}",
                        transform = LayerTransform(xMm = 0.0, yMm = 0.0, widthMm = widthMm, heightMm = heightMm),
                        assetPath = stored.relativePath,
                    )
                    result += com.docstudio.core.model.Page(
                        size = com.docstudio.core.model.PageSize(widthMm, heightMm),
                        layers = listOf(layer),
                    )
                } finally {
                    bitmap.recycle()
                }
            }
        }
        return result
    }

    fun handleCameraResult(file: File, success: Boolean) {
        if (!success || file.length() == 0L) {
            file.delete()
            if (success) notify("Camera did not return a photo.")
            return
        }
        importImage { pid ->
            try {
                file.inputStream().use { input ->
                    assetStore.storeStream(pid, input, "camera-${System.currentTimeMillis()}.jpg", "image/jpeg")
                }
            } finally {
                file.delete()
            }
        }
    }

    private fun importImage(
        replaceLayerId: String? = null,
        importAsset: suspend (String) -> StoredAsset,
    ) {
        val state = _ui.value
        val pid = state.projectId
        if (state.loadState != EditorLoadState.CONTENT || pid.isBlank()) return
        if (state.isBusy) return
        _ui.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                val stored = importAsset(pid)
                val assetFile = assetStore.assetFile(pid, stored.relativePath)
                val sample = withContext(defaultDispatcher) {
                    runCatching { ImageLoader.decode(assetFile, SAMPLE_DECODE_DIM) }.getOrNull()
                }
                if (sample == null) {
                    assetFile.delete()
                    notify("That file could not be opened as an image.")
                    return@launch
                }
                val aspect = sample.width.toDouble() / sample.height.toDouble()
                sample.recycle()
                val page = _ui.value.page ?: return@launch
                val pageIdx = _ui.value.pageIndex
                if (replaceLayerId != null) {
                    val current = page.layers.firstOrNull { it.id == replaceLayerId } as? ImageLayer
                    if (current == null) {
                        notify("That frame is no longer on the page.")
                        return@launch
                    }
                    val slot = page.templateSlots().firstOrNull { current.occupiesSlot(it) }
                        ?: PageSlot(current.id, current.name, current.transform.copy(rotationDeg = 0.0))
                    val base = ImageLayer(
                        name = current.name,
                        transform = slot.transform,
                        assetPath = stored.relativePath,
                    )
                    val replacement = fitLayerInSlot(base, slot, aspect).copy(
                        id = current.id,
                        opacity = current.opacity,
                        visible = current.visible,
                    )
                    val replaced = commit { proj ->
                        proj.replaceLayer(pageIdx, current.id) { replacement }
                    }
                    if (replaced) {
                        notify("Frame photo replaced. Crop adjust karke frame me exact fit karo.")
                        enterCropMode()
                    }
                    return@launch
                }

                val slots = page.templateSlots()
                val emptySlots = slots.filter { slot ->
                    page.layers.none { it is ImageLayer && it.occupiesSlot(slot) }
                }
                val anyFilled = slots.isNotEmpty() && emptySlots.size != slots.size
                if (slots.isNotEmpty() && emptySlots.isNotEmpty() && !anyFilled && slots.size > 2) {
                    // One-photo workflow (passport sheets): first imported photo fills every frame.
                    val assetName = stored.fileName.substringBeforeLast('.').take(24).ifBlank { "Photo" }
                    val base = ImageLayer(
                        name = assetName,
                        transform = LayerTransform(xMm = 0.0, yMm = 0.0, widthMm = 1.0, heightMm = 1.0),
                        assetPath = stored.relativePath,
                    )
                    val copies = slots.mapIndexed { index, slot ->
                        fitLayerInSlot(base, slot, aspect).copy(
                            id = newDocumentId(),
                            name = "$assetName ${index + 1}".take(40),
                        )
                    }
                    _ui.update {
                        it.copy(
                            selectedLayerId = copies.first().id,
                            mode = EditorMode.SELECT,
                            panel = null,
                            perspectiveDraft = null,
                        )
                    }
                    val inserted = commit { proj ->
                        proj.updatePage(pageIdx) { p -> p.copy(layers = p.layers + copies) }
                    }
                    if (inserted) {
                        notify("Photo added to all ${copies.size} frames. Crop adjust karo — edits linked frames par sync honge.")
                        enterCropMode()
                    } else {
                        _ui.update { it.copy(selectedLayerId = null) }
                    }
                } else if (slots.isNotEmpty() && emptySlots.isNotEmpty()) {
                    // ID front/back sheets and refills after deleting a frame photo:
                    // fit only into the first empty frame, then open crop so the
                    // photo is adjusted to the frame before it settles.
                    val slot = emptySlots.first()
                    val assetName = stored.fileName.substringBeforeLast('.').take(24).ifBlank { "Photo" }
                    val base = ImageLayer(
                        name = assetName,
                        transform = slot.transform,
                        assetPath = stored.relativePath,
                    )
                    val placed = fitLayerInSlot(base, slot, aspect).copy(
                        id = newDocumentId(),
                        name = assetName.take(40),
                    )
                    _ui.update {
                        it.copy(
                            selectedLayerId = placed.id,
                            mode = EditorMode.SELECT,
                            panel = null,
                            perspectiveDraft = null,
                        )
                    }
                    val inserted = commit { proj ->
                        proj.updatePage(pageIdx) { p -> p.copy(layers = p.layers + placed) }
                    }
                    if (inserted) {
                        notify("Photo ${slot.label} frame me exact fit ho gayi. Ab crop adjust karo.")
                        enterCropMode()
                    } else {
                        _ui.update { it.copy(selectedLayerId = null) }
                    }
                } else {
                    val layer = buildImageLayer(stored, aspect, page)
                    addLayerAndSelect(layer)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: OutOfMemoryError) {
                notify("This image is too large to open on this device.")
            } catch (error: Exception) {
                notify("Could not import the image: ${error.message ?: "unknown error"}")
            } finally {
                _ui.update { it.copy(isBusy = false) }
            }
        }
    }

    private fun buildImageLayer(stored: StoredAsset, aspect: Double, page: Page): ImageLayer {
        val pageW = page.size.widthMm
        val pageH = page.size.heightMm
        val maxW = pageW * 0.88
        val maxH = pageH * 0.88
        val width = if (maxW / maxH > aspect) maxH * aspect else maxW
        val height = width / aspect
        val assetName = stored.fileName.substringBeforeLast('.').take(28).ifBlank { "Image" }
        return ImageLayer(
            name = assetName,
            transform = LayerTransform(
                xMm = (pageW - width) / 2.0,
                yMm = (pageH - height) / 2.0,
                widthMm = width,
                heightMm = height,
            ),
            assetPath = stored.relativePath,
        )
    }

    fun addQrCode(content: String) {
        val text = content.trim()
        if (text.isEmpty()) return
        val state = _ui.value
        if (state.loadState != EditorLoadState.CONTENT || state.isBusy) return
        _ui.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                val png = withContext(defaultDispatcher) { QrCodeGenerator.encodeToPng(text, QR_PNG_SIZE) }
                if (png == null) {
                    notify("This text is too long to fit in a QR code.")
                    return@launch
                }
                val stored = assetStore.storeBytes(state.projectId, png, "qr.png", "image/png")
                val page = _ui.value.page ?: return@launch
                val sizeMm = min(page.size.widthMm, page.size.heightMm) * 0.45
                val layer = ImageLayer(
                    name = "QR code",
                    transform = LayerTransform(
                        xMm = (page.size.widthMm - sizeMm) / 2.0,
                        yMm = (page.size.heightMm - sizeMm) / 2.0,
                        widthMm = sizeMm,
                        heightMm = sizeMm,
                    ),
                    assetPath = stored.relativePath,
                    backgroundColorArgb = 0xFFFFFFFF.toInt(),
                )
                addLayerAndSelect(layer)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                notify("Could not create the QR code: ${error.message ?: "unknown error"}")
            } finally {
                _ui.update { it.copy(isBusy = false) }
            }
        }
    }

    fun addTextLayer(
        text: String,
        fontSizePt: Float,
        colorArgb: Int,
        bold: Boolean,
        italic: Boolean,
        alignment: TextAlignment,
        fontFamily: FontFamily = FontFamily.SANS,
    ) {
        if (text.isBlank()) return
        val page = _ui.value.page ?: return
        val pageW = page.size.widthMm
        val pageH = page.size.heightMm
        val widthMm = pageW * 0.8
        val heightMm = estimateTextHeightMm(text, widthMm, fontSizePt.toDouble())
            .coerceAtLeast(8.0)
            .coerceAtMost(pageH * 0.8)
        val stagger = ((page.layers.size % 5) - 2) * 6.0
        val y = ((pageH - heightMm) / 2.0 + stagger).coerceIn(4.0, max(4.0, pageH - heightMm - 4.0))
        val name = text.trim().lineSequence().firstOrNull()?.take(24)?.ifBlank { "Text" } ?: "Text"
        addLayerAndSelect(
            TextLayer(
                name = name,
                transform = LayerTransform(
                    xMm = (pageW - widthMm) / 2.0,
                    yMm = y,
                    widthMm = widthMm,
                    heightMm = heightMm,
                ),
                text = text,
                fontSizePt = fontSizePt.coerceIn(4f, 144f),
                colorArgb = colorArgb,
                bold = bold,
                italic = italic,
                alignment = alignment,
                fontFamily = fontFamily,
            ),
        )
    }

    private fun estimateTextHeightMm(text: String, widthMm: Double, fontSizePt: Double): Double {
        val lines = estimateTextLines(text, widthMm, fontSizePt)
        val lineHeightMm = fontSizePt * 0.3528 * 1.25
        return lines * lineHeightMm + 4.0
    }

    private fun estimateTextLines(text: String, widthMm: Double, fontSizePt: Double): Int {
        val charWidthMm = fontSizePt * 0.3528 * 0.55
        val charsPerLine = max(1, (widthMm / charWidthMm).toInt())
        return text.split('\n').sumOf { paragraph ->
            if (paragraph.isEmpty()) 1 else ceil(paragraph.length.toDouble() / charsPerLine).toInt()
        }.coerceAtLeast(1)
    }

    fun addShapeLayer(kind: ShapeKind, colorArgb: Int) {
        val page = _ui.value.page ?: return
        val pageW = page.size.widthMm
        val pageH = page.size.heightMm
        val width = min(if (kind == ShapeKind.LINE) 64.0 else 60.0, pageW * 0.8)
        val height = if (kind == ShapeKind.LINE) 8.0 else min(36.0, pageH * 0.4)
        val stagger = ((page.layers.size % 4) * 6.0)
        val x = (pageW - width) / 2.0 + stagger
        val y = (pageH - height) / 2.0 + stagger
        val layer = if (kind == ShapeKind.LINE) {
            ShapeLayer(
                name = "Line",
                transform = LayerTransform(x, y, width, height),
                shape = ShapeKind.LINE,
                fillColorArgb = null,
                strokeColorArgb = colorArgb,
                strokeWidthMm = 0.8,
            )
        } else {
            ShapeLayer(
                name = if (kind == ShapeKind.ELLIPSE) "Ellipse" else "Rectangle",
                transform = LayerTransform(x, y, width, height),
                shape = kind,
                fillColorArgb = colorArgb,
                strokeColorArgb = null,
                strokeWidthMm = 0.0,
            )
        }
        addLayerAndSelect(layer)
    }

    // ------------------------------------------------------------------ layers

    fun deleteSelectedLayer() {
        val id = _ui.value.selectedLayerId ?: return
        deleteLayer(id)
    }

    fun deleteLayer(layerId: String) {
        val pageIdx = _ui.value.pageIndex
        finishTransaction()
        commit { proj ->
            proj.updatePage(pageIdx) { page -> page.copy(layers = page.layers.filterNot { it.id == layerId }) }
        }
        // commit() finishes any transaction; ensure selection-dependent UI is cleared
        _ui.update { state ->
            if (state.selectedLayerId == layerId) {
                state.copy(selectedLayerId = null, mode = EditorMode.SELECT, perspectiveDraft = null)
            } else {
                state
            }
        }
    }

    fun duplicateSelectedLayer() {
        val page = _ui.value.page ?: return
        val layer = _ui.value.selectedLayer ?: return
        val copy = copyLayerWithNewId(layer, page.size)
        val pageIdx = _ui.value.pageIndex
        _ui.update { it.copy(selectedLayerId = copy.id, mode = EditorMode.SELECT, perspectiveDraft = null) }
        val inserted = commit { proj ->
            proj.updatePage(pageIdx) { p ->
                val index = p.layers.indexOfFirst { it.id == layer.id }
                if (index < 0) p
                else p.copy(layers = p.layers.toMutableList().apply { add(index + 1, copy) })
            }
        }
        if (!inserted) _ui.update { it.copy(selectedLayerId = layer.id) }
    }

    fun toggleLayerVisibility(layerId: String) {
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.replaceLayer(pageIdx, layerId) { layer -> layer.withCommon(visible = !layer.visible) }
        }
    }

    fun bringLayerForward(layerId: String) = moveLayerInStack(layerId, +1)

    fun sendLayerBackward(layerId: String) = moveLayerInStack(layerId, -1)

    private fun moveLayerInStack(layerId: String, delta: Int) {
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.updatePage(pageIdx) { page ->
                val index = page.layers.indexOfFirst { it.id == layerId }
                val target = index + delta
                if (index < 0 || target !in page.layers.indices) {
                    page
                } else {
                    val mutable = page.layers.toMutableList()
                    val layer = mutable.removeAt(index)
                    mutable.add(target, layer)
                    page.copy(layers = mutable)
                }
            }
        }
    }

    // --------------------------------------------------------------- image ops

    private fun selectedImageLayer(): ImageLayer? = _ui.value.selectedLayer as? ImageLayer

    private fun updateSelectedImage(transform: (ImageLayer) -> ImageLayer, transient: Boolean): Boolean {
        val state = _ui.value
        val id = state.selectedLayerId ?: return false
        val autoSync = state.autoSyncTemplateSlots
        val op: (Project) -> Project = { proj ->
            val pageIdx = pageIndexOf(proj)
            val currentPage = proj.pages.getOrNull(pageIdx)
            if (currentPage == null) {
                proj
            } else {
                val slots = currentPage.templateSlots()
                val changed = currentPage.copy(
                    layers = currentPage.layers.map { layer ->
                        if (layer.id == id && layer is ImageLayer) transform(layer) else layer
                    },
                )
                val nextPage = if (autoSync && slots.isNotEmpty()) {
                    syncLinkedSlotLayers(changed, id, slots)
                } else {
                    changed
                }
                proj.updatePage(pageIdx) { nextPage }
            }
        }
        return if (transient) editTransient(op) else commit(op)
    }

    /** Toggles whether edits to one template photo are mirrored to its linked frames. */
    fun setAutoSyncTemplateSlots(enabled: Boolean) {
        _ui.update { it.copy(autoSyncTemplateSlots = enabled) }
        if (enabled) {
            val state = _ui.value
            val selected = state.selectedLayer as? ImageLayer ?: return
            val page = state.page ?: return
            val slots = page.templateSlots()
            if (slots.isEmpty() || !selected.occupiesAnySlot(slots)) return
            val pageIdx = state.pageIndex
            commit { proj ->
                proj.updatePage(pageIdx) { p -> syncLinkedSlotLayers(p, selected.id, slots, force = true) }
            }
        }
    }

    private fun syncLinkedSlotLayers(
        page: Page,
        sourceLayerId: String,
        slots: List<PageSlot>,
        force: Boolean = false,
    ): Page {
        val source = page.layers.firstOrNull { it.id == sourceLayerId } as? ImageLayer ?: return page
        if (!slots.any { source.occupiesSlot(it) }) return page
        var changed = false
        val layers = page.layers.map { layer ->
            if (layer is ImageLayer && layer.id != source.id &&
                layer.assetPath == source.assetPath && slots.any { layer.occupiesSlot(it) }
            ) {
                val synced = layer.copy(
                    sourceRotationDeg = source.sourceRotationDeg,
                    perspective = source.perspective,
                    crop = source.crop,
                    removeBackground = source.removeBackground,
                    backgroundColorArgb = source.backgroundColorArgb,
                    backgroundTolerance = source.backgroundTolerance,
                    adjustments = source.adjustments,
                )
                if (synced != layer) changed = true
                synced
            } else {
                layer
            }
        }
        return if (changed) page.copy(layers = layers) else if (force) page else page
    }

    fun updateAdjustments(transform: (ImageAdjustments) -> ImageAdjustments) {
        updateSelectedImage({ it.copy(adjustments = transform(it.adjustments)) }, transient = true)
    }

    fun resetAdjustments() {
        updateSelectedImage({ it.copy(adjustments = ImageAdjustments()) }, transient = false)
    }

    // Crop ---------------------------------------------------------------

    /** Updates crop-mode pinch zoom/pan (preview only, not saved in the project). */
    fun setCropView(zoom: Float, panXMm: Float, panYMm: Float) {
        val page = _ui.value.page
        val maxPanX = ((page?.size?.widthMm ?: 100.0) / 2.0).toFloat()
        val maxPanY = ((page?.size?.heightMm ?: 100.0) / 2.0).toFloat()
        _ui.update {
            it.copy(
                cropZoom = zoom.coerceIn(1f, 6f),
                cropPanX = panXMm.coerceIn(-maxPanX, maxPanX),
                cropPanY = panYMm.coerceIn(-maxPanY, maxPanY),
            )
        }
    }

    fun enterCropMode() {
        val image = selectedImageLayer()
        if (image == null) {
            notify("Select an image layer to crop.")
            return
        }
        finishTransaction()
        _ui.update {
            it.copy(mode = EditorMode.CROP, panel = null, perspectiveDraft = null, cropZoom = 1f, cropPanX = 0f, cropPanY = 0f)
        }
        project?.let { schedulePreview(it, EditorMode.CROP, image.id, _ui.value.pageIndex) }
    }

    fun updateCrop(crop: CropRect) {
        updateSelectedImage({ it.copy(crop = crop) }, transient = true)
    }

    fun resetCrop() {
        updateSelectedImage({ it.copy(crop = CropRect.FULL) }, transient = true)
    }

    fun doneCrop() {
        finishTransaction()
        val state = _ui.value
        _ui.update { it.copy(mode = EditorMode.SELECT) }
        project?.let { schedulePreview(it, EditorMode.SELECT, state.selectedLayerId, state.pageIndex) }
    }

    fun cancelCrop() {
        discardTransaction()
        val state = _ui.value
        _ui.update { it.copy(mode = EditorMode.SELECT, perspectiveDraft = null) }
        project?.let { schedulePreview(it, EditorMode.SELECT, state.selectedLayerId, state.pageIndex) }
    }

    // Perspective --------------------------------------------------------

    fun enterPerspectiveMode() {
        val image = selectedImageLayer()
        if (image == null) {
            notify("Select an image layer to correct its perspective.")
            return
        }
        finishTransaction()
        _ui.update {
            it.copy(
                mode = EditorMode.PERSPECTIVE,
                panel = null,
                perspectiveDraft = image.perspective ?: PerspectiveQuad(),
            )
        }
        project?.let { schedulePreview(it, EditorMode.PERSPECTIVE, image.id, _ui.value.pageIndex) }
    }

    fun updatePerspectiveCorner(index: Int, point: NormalizedPoint) {
        if (_ui.value.mode != EditorMode.PERSPECTIVE) return
        _ui.update { state ->
            val draft = state.perspectiveDraft ?: PerspectiveQuad()
            state.copy(perspectiveDraft = draft.withCorner(index, point))
        }
    }

    fun resetPerspectiveDraft() {
        if (_ui.value.mode != EditorMode.PERSPECTIVE) return
        _ui.update { it.copy(perspectiveDraft = PerspectiveQuad()) }
    }

    fun applyPerspective() {
        val image = selectedImageLayer() ?: run {
            cancelPerspective()
            return
        }
        val draft = _ui.value.perspectiveDraft ?: PerspectiveQuad()
        val pageIdx = _ui.value.pageIndex
        _ui.update { it.copy(mode = EditorMode.SELECT, perspectiveDraft = null) }
        commit { proj ->
            proj.replaceLayer(pageIdx, image.id) { layer ->
                if (layer is ImageLayer) {
                    layer.copy(
                        perspective = draft.takeUnless { it.isIdentity },
                        crop = CropRect.FULL,
                    )
                } else {
                    layer
                }
            }
        }
        // Refresh even when the commit was a no-op, because the preview was temporarily showing the unwarped source.
        project?.let { schedulePreview(it, EditorMode.SELECT, image.id, _ui.value.pageIndex) }
    }

    fun cancelPerspective() {
        finishTransaction()
        val state = _ui.value
        _ui.update { it.copy(mode = EditorMode.SELECT, perspectiveDraft = null) }
        project?.let { schedulePreview(it, EditorMode.SELECT, state.selectedLayerId, state.pageIndex) }
    }

    // Background ---------------------------------------------------------

    fun setRemoveBackground(enabled: Boolean) {
        updateSelectedImage({ it.copy(removeBackground = enabled) }, transient = false)
    }

    fun setBackgroundColor(colorArgb: Int) {
        updateSelectedImage({ it.copy(backgroundColorArgb = colorArgb) }, transient = false)
    }

    fun setBackgroundTolerance(tolerance: Float) {
        updateSelectedImage({ it.copy(backgroundTolerance = tolerance.coerceIn(0.01f, 0.45f)) }, transient = true)
    }

    // Rotate source ------------------------------------------------------

    fun rotateSelectedSource(clockwise: Boolean) {
        val image = selectedImageLayer()
        if (image == null) {
            notify("Select an image layer to rotate.")
            return
        }
        val pageSize = _ui.value.page?.size ?: return
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.replaceLayer(pageIdx, image.id) { layer ->
                if (layer is ImageLayer) {
                    val rotated = layer.rotateSource(if (clockwise) 1 else -1)
                    rotated.copy(transform = fitTransformToPage(rotated.transform, pageSize))
                } else {
                    layer
                }
            }
        }
    }

    // Draw / signature ---------------------------------------------------

    fun startDraw() {
        finishTransaction()
        _ui.update { it.copy(mode = EditorMode.DRAW, panel = null, perspectiveDraft = null) }
    }

    fun cancelDraw() {
        finishTransaction()
        _ui.update { it.copy(mode = EditorMode.SELECT, perspectiveDraft = null) }
    }

    fun setDrawColor(colorArgb: Int) {
        _ui.update { it.copy(drawColorArgb = colorArgb) }
    }

    fun setDrawWidth(widthMm: Double) {
        _ui.update { it.copy(drawWidthMm = widthMm.coerceIn(0.2, 4.0)) }
    }

    fun addInkStrokes(strokes: List<List<PagePoint>>, colorArgb: Int, strokeWidthMm: Double) {
        val newLayers = strokes.mapNotNull { stroke -> strokeToInkLayer(stroke, colorArgb, strokeWidthMm) }
        if (newLayers.isEmpty()) {
            cancelDraw()
            return
        }
        val pageIdx = _ui.value.pageIndex
        _ui.update {
            it.copy(
                mode = EditorMode.SELECT,
                perspectiveDraft = null,
                panel = null,
                selectedLayerId = newLayers.last().id,
            )
        }
        val added = commit { proj ->
            proj.updatePage(pageIdx) { page -> page.copy(layers = page.layers + newLayers) }
        }
        if (!added) _ui.update { it.copy(selectedLayerId = null) }
    }

    private fun strokeToInkLayer(
        stroke: List<PagePoint>,
        colorArgb: Int,
        strokeWidthMm: Double,
    ): InkLayer? {
        if (stroke.isEmpty()) return null
        val pad = max(1.0, strokeWidthMm * 1.5)
        val minX = stroke.minOf { it.xMm }
        val maxX = stroke.maxOf { it.xMm }
        val minY = stroke.minOf { it.yMm }
        val maxY = stroke.maxOf { it.yMm }
        var left = minX - pad
        var top = minY - pad
        var right = maxX + pad
        var bottom = maxY + pad
        // Guarantee a minimum box size so a single tap still has a valid transform.
        if (right - left < 2.0) {
            val cx = (left + right) / 2.0
            left = cx - 1.0
            right = cx + 1.0
        }
        if (bottom - top < 2.0) {
            val cy = (top + bottom) / 2.0
            top = cy - 1.0
            bottom = cy + 1.0
        }
        val width = right - left
        val height = bottom - top
        val points = stroke.map { point ->
            NormalizedPoint(
                x = ((point.xMm - left) / width).toFloat().coerceIn(0f, 1f),
                y = ((point.yMm - top) / height).toFloat().coerceIn(0f, 1f),
            )
        }
        return InkLayer(
            name = "Ink",
            transform = LayerTransform(left, top, width, height),
            points = points,
            colorArgb = colorArgb,
            strokeWidthMm = strokeWidthMm.coerceIn(0.2, 4.0),
        )
    }

    // Text / shape / ink properties --------------------------------------

    private fun updateSelectedLayer(transform: (Layer) -> Layer, transient: Boolean): Boolean {
        val id = _ui.value.selectedLayerId ?: return false
        val op: (Project) -> Project = { proj -> proj.replaceLayer(pageIndexOf(proj), id, transform) }
        return if (transient) editTransient(op) else commit(op)
    }

    fun updateSelectedText(transform: (TextLayer) -> TextLayer) {
        updateSelectedLayer({ layer -> if (layer is TextLayer) transform(layer) else layer }, transient = true)
    }

    fun setSelectedTextColor(colorArgb: Int) {
        updateSelectedLayer({ layer -> if (layer is TextLayer) layer.copy(colorArgb = colorArgb) else layer }, transient = false)
    }

    /** Applies the full text dialog result to the selected text layer as one undo step. */
    fun applyTextEdit(
        text: String,
        fontSizePt: Float,
        colorArgb: Int,
        bold: Boolean,
        italic: Boolean,
        alignment: TextAlignment,
        fontFamily: FontFamily = FontFamily.SANS,
    ) {
        val layer = _ui.value.selectedLayer as? TextLayer ?: return
        if (text.isBlank()) return
        val pageH = _ui.value.page?.size?.heightMm ?: return
        val clampedSize = fontSizePt.coerceIn(4f, 144f)
        val height = estimateTextHeightMm(text, layer.transform.widthMm, clampedSize.toDouble())
            .coerceAtMost(pageH * 0.9)
        val top = layer.transform.yMm.coerceIn(0.0, max(0.0, pageH - height))
        val applied = editTransient { proj ->
            proj.replaceLayer(pageIndexOf(proj), layer.id) { l ->
                if (l is TextLayer) {
                    l.copy(
                        text = text,
                        name = text.trim().lineSequence().firstOrNull()?.take(24)?.ifBlank { "Text" } ?: "Text",
                        fontSizePt = clampedSize,
                        colorArgb = colorArgb,
                        bold = bold,
                        italic = italic,
                        alignment = alignment,
                        fontFamily = fontFamily,
                        transform = l.transform.copy(yMm = top, heightMm = height),
                    )
                } else {
                    l
                }
            }
        }
        if (applied) finishTransaction()
    }

    fun setSelectedShapeColor(colorArgb: Int) {
        updateSelectedLayer({ layer ->
            if (layer is ShapeLayer) {
                if (layer.shape == ShapeKind.LINE) layer.copy(strokeColorArgb = colorArgb, fillColorArgb = null)
                else layer.copy(fillColorArgb = colorArgb)
            } else {
                layer
            }
        }, transient = false)
    }

    fun setSelectedInkColor(colorArgb: Int) {
        updateSelectedLayer({ layer -> if (layer is InkLayer) layer.copy(colorArgb = colorArgb) else layer }, transient = false)
    }

    fun updateSelectedInkWidth(widthMm: Double) {
        updateSelectedLayer(
            { layer -> if (layer is InkLayer) layer.copy(strokeWidthMm = widthMm.coerceIn(0.2, 4.0)) else layer },
            transient = true,
        )
    }

    fun setImageSelection(selection: com.docstudio.core.model.ImageSelection?) {
        updateSelectedImage({ it.copy(selection = selection) }, transient = false)
    }

    fun updateImageSelection(transform: (com.docstudio.core.model.ImageSelection) -> com.docstudio.core.model.ImageSelection) {
        updateSelectedImage(
            { layer -> layer.selection?.let { layer.copy(selection = transform(it)) } ?: layer },
            transient = true,
        )
    }

    fun setSelectedShapeKind(kind: ShapeKind) {
        updateSelectedLayer({ layer ->
            if (layer is ShapeLayer) {
                if (kind == ShapeKind.LINE) {
                    layer.copy(
                        shape = kind,
                        strokeColorArgb = layer.strokeColorArgb ?: layer.fillColorArgb ?: 0xFF111111.toInt(),
                        fillColorArgb = null,
                        strokeWidthMm = if (layer.strokeWidthMm > 0.0) layer.strokeWidthMm else 0.8,
                    )
                } else {
                    layer.copy(
                        shape = kind,
                        fillColorArgb = layer.fillColorArgb ?: layer.strokeColorArgb ?: 0xFFE5E7EB.toInt(),
                    )
                }
            } else {
                layer
            }
        }, transient = false)
    }

    fun setSelectedShapeStrokeColor(colorArgb: Int) {
        updateSelectedLayer({ layer ->
            if (layer is ShapeLayer) layer.copy(strokeColorArgb = colorArgb) else layer
        }, transient = false)
    }

    fun updateSelectedShapeStrokeWidth(widthMm: Double) {
        updateSelectedLayer(
            { layer -> if (layer is ShapeLayer) layer.copy(strokeWidthMm = widthMm.coerceIn(0.0, 8.0)) else layer },
            transient = true,
        )
    }

    fun updateSelectedShapeCornerRadius(radiusMm: Double) {
        updateSelectedLayer(
            { layer -> if (layer is ShapeLayer) layer.copy(cornerRadiusMm = radiusMm.coerceIn(0.0, 30.0)) else layer },
            transient = true,
        )
    }

    /** Adds an emoji sticker as a large text layer centred on the page. */
    fun addSticker(emoji: String) {
        val page = _ui.value.page ?: return
        val box = min(page.size.widthMm, page.size.heightMm) * 0.28
        val layer = TextLayer(
            name = "Sticker $emoji".take(24),
            transform = LayerTransform(
                xMm = (page.size.widthMm - box) / 2.0,
                yMm = (page.size.heightMm - box) / 2.0,
                widthMm = box,
                heightMm = box,
            ),
            text = emoji,
            fontSizePt = 72f,
            alignment = TextAlignment.CENTER,
        )
        addLayerAndSelect(layer)
        notify("Sticker add ho gaya — drag karke sahi jagah rakho.")
    }

    fun updateSelectedOpacity(opacity: Float) {
        val clamped = opacity.coerceIn(0f, 1f)
        updateSelectedLayer({ layer -> layer.withCommon(opacity = clamped) }, transient = true)
    }

    // Page management ----------------------------------------------------

    /** Switches to the page at [index] without changing the document. */
    fun selectPage(index: Int) {
        val current = project ?: return
        if (index !in current.pages.indices || index == _ui.value.pageIndex) return
        finishTransaction()
        _ui.update {
            it.copy(
                pageIndex = index,
                selectedLayerId = null,
                mode = EditorMode.SELECT,
                perspectiveDraft = null,
            )
        }
        applyProject(current, persist = false, renderPreview = true)
    }

    /** Inserts a blank page with the same paper size right after the current page. */
    fun addPage() {
        finishTransaction()
        val current = project ?: return
        val pageIdx = _ui.value.pageIndex.coerceIn(0, current.pages.lastIndex)
        val newPage = Page(size = current.pages[pageIdx].size)
        val next = current.addPage(newPage, index = pageIdx + 1)
        pushUndo(current)
        project = next
        _ui.update {
            it.copy(
                pageIndex = pageIdx + 1,
                selectedLayerId = null,
                mode = EditorMode.SELECT,
                perspectiveDraft = null,
            )
        }
        applyProject(next, persist = true, renderPreview = true)
    }

    /** Inserts a copy (fresh ids, shared assets) of the current page after it. */
    fun duplicatePage() {
        finishTransaction()
        val current = project ?: return
        val pageIdx = _ui.value.pageIndex.coerceIn(0, current.pages.lastIndex)
        val next = current.duplicatePage(pageIdx)
        if (next == current) return
        pushUndo(current)
        project = next
        _ui.update {
            it.copy(
                pageIndex = pageIdx + 1,
                selectedLayerId = null,
                mode = EditorMode.SELECT,
                perspectiveDraft = null,
            )
        }
        applyProject(next, persist = true, renderPreview = true)
    }

    /** Deletes page [index]; a project always keeps at least one page. */
    fun deletePage(index: Int = _ui.value.pageIndex) {
        finishTransaction()
        val current = project ?: return
        if (index !in current.pages.indices) return
        if (current.pages.size <= 1) {
            notify("A project needs at least one page.")
            return
        }
        val currentIdx = _ui.value.pageIndex.coerceIn(0, current.pages.lastIndex)
        val newIndex = when {
            index < currentIdx -> currentIdx - 1
            index == currentIdx -> currentIdx.coerceAtMost(current.pages.size - 2)
            else -> currentIdx
        }
        val next = current.deletePage(index)
        if (next == current) return
        pushUndo(current)
        project = next
        _ui.update {
            it.copy(
                pageIndex = newIndex,
                selectedLayerId = null,
                mode = EditorMode.SELECT,
                perspectiveDraft = null,
            )
        }
        applyProject(next, persist = true, renderPreview = true)
    }

    /** Moves the current page by [delta] positions (-1 = earlier, +1 = later). */
    fun moveCurrentPage(delta: Int) {
        finishTransaction()
        val current = project ?: return
        val from = _ui.value.pageIndex.coerceIn(0, current.pages.lastIndex)
        val to = (from + delta).coerceIn(0, current.pages.lastIndex)
        if (to == from) return
        val next = current.movePage(from, to)
        if (next == current) return
        pushUndo(current)
        project = next
        _ui.update { it.copy(pageIndex = to) }
        applyProject(next, persist = true, renderPreview = true)
    }

    /** Copies the current page's paper size and orientation to every page. */
    fun applyCurrentPageSizeToAll() {
        val current = project ?: return
        val size = current.pages.getOrNull(_ui.value.pageIndex)?.size ?: return
        if (current.pages.all { it.size == size }) {
            notify("All pages already use this size.")
            return
        }
        commit { proj -> proj.copy(pages = proj.pages.map { it.copy(size = size) }) }
    }

    /** Removes template guide frames, labels and hints from the current page. */
    fun removeTemplateGuides() {
        val pageIdx = _ui.value.pageIndex
        val changed = commit { proj ->
            proj.updatePage(pageIdx) { page ->
                val cleaned = page.withoutTemplateGuides()
                if (cleaned == page) page else cleaned
            }
        }
        if (!changed) notify("This page has no template guides.")
    }

    // Template frames ----------------------------------------------------

    /** Fits the selected photo exactly into the template frame, center-cropping to its ratio. */
    fun placeSelectedImageInSlot(slotLayerId: String) {
        val layer = _ui.value.selectedLayer as? ImageLayer ?: run {
            notify("Select a photo layer first.")
            return
        }
        val state = _ui.value
        val slot = state.page?.templateSlots()?.firstOrNull { it.layerId == slotLayerId } ?: return
        val projectId = state.projectId
        val autoSync = state.autoSyncTemplateSlots
        viewModelScope.launch {
            val aspect = withContext(defaultDispatcher) { contentAspectOf(layer, projectId) }
            val pageIdx = _ui.value.pageIndex
            val placed = fitLayerInSlot(layer, slot, aspect)
            _ui.update { it.copy(selectedLayerId = placed.id) }
            val done = commit { proj ->
                proj.updatePage(pageIdx) { page ->
                    val remaining = page.layers.filterNot { candidate ->
                        candidate.id == layer.id || (candidate is ImageLayer && candidate.occupiesSlot(slot))
                    }
                    val rebuilt = page.copy(layers = remaining + placed)
                    if (autoSync) syncLinkedSlotLayers(rebuilt, placed.id, page.templateSlots()) else rebuilt
                }
            }
            if (done) enterCropMode()
        }
    }

    /**
     * Copies the selected photo into every template frame of the current page
     * (one undo step). Useful for passport sheets with many identical photos.
     */
    fun fillAllSlotsWithSelectedImage() {
        val layer = _ui.value.selectedLayer as? ImageLayer ?: run {
            notify("Select a photo layer first.")
            return
        }
        val state = _ui.value
        val slots = state.page?.templateSlots().orEmpty()
        if (slots.isEmpty()) return
        val projectId = state.projectId
        viewModelScope.launch {
            val aspect = withContext(defaultDispatcher) { contentAspectOf(layer, projectId) }
            val pageIdx = _ui.value.pageIndex
            val copies = slots.mapIndexed { index, slot ->
                val placed = fitLayerInSlot(layer, slot, aspect)
                placed.copy(
                    id = newDocumentId(),
                    name = "${layer.name.take(24)} ${index + 1}".take(40),
                )
            }
            _ui.update {
                it.copy(
                    selectedLayerId = copies.first().id,
                    mode = EditorMode.SELECT,
                    perspectiveDraft = null,
                )
            }
            val inserted = commit { proj ->
                proj.updatePage(pageIdx) { page ->
                    if (page.layers.none { it.id == layer.id } && slots.none { slot ->
                            page.layers.any { it is ImageLayer && it.occupiesSlot(slot) }
                        }
                    ) {
                        page
                    } else {
                        val withoutFramePhotos = page.layers.filterNot { existing ->
                            existing.id == layer.id || (existing is ImageLayer && slots.any { existing.occupiesSlot(it) })
                        }
                        page.copy(layers = withoutFramePhotos + copies)
                    }
                }
            }
            if (!inserted) _ui.update { it.copy(selectedLayerId = layer.id) }
        }
    }

    private fun fitLayerInSlot(layer: ImageLayer, slot: PageSlot, contentAspect: Double?): ImageLayer {
        val slotTransform = slot.transform.copy(rotationDeg = 0.0)
        return if (contentAspect != null) {
            layer.copy(
                crop = layer.crop.centerCropToAspect(contentAspect, slot.aspectRatio),
                transform = slotTransform,
            )
        } else {
            layer.copy(transform = layer.transform.containWithin(slotTransform))
        }
    }

    /**
     * Aspect ratio (width / height) of the content produced by the layer's
     * non-destructive pipeline before it is stretched into the transform box.
     * Returns null when the asset cannot be decoded.
     */
    private fun contentAspectOf(layer: ImageLayer, projectId: String): Double? {
        val file = runCatching { assetStore.assetFile(projectId, layer.assetPath) }.getOrNull() ?: return null
        val sample = runCatching { ImageLoader.decode(file, ASPECT_SAMPLE_DIM) }.getOrNull() ?: return null
        val outWidth: Double
        val outHeight: Double
        try {
            var w = sample.width.toDouble()
            var h = sample.height.toDouble()
            if (layer.sourceRotationDeg % 180 != 0) {
                val tmp = w
                w = h
                h = tmp
            }
            val quad = layer.perspective?.takeUnless { it.isIdentity }
            if (quad != null) {
                val pxW = w
                val pxH = h
                fun edge(ax: Double, ay: Double, bx: Double, by: Double): Double =
                    kotlin.math.hypot(ax - bx, ay - by)
                val tlX = quad.topLeft.x * pxW
                val tlY = quad.topLeft.y * pxH
                val trX = quad.topRight.x * pxW
                val trY = quad.topRight.y * pxH
                val brX = quad.bottomRight.x * pxW
                val brY = quad.bottomRight.y * pxH
                val blX = quad.bottomLeft.x * pxW
                val blY = quad.bottomLeft.y * pxH
                w = max(edge(tlX, tlY, trX, trY), edge(blX, blY, brX, brY))
                h = max(edge(tlX, tlY, blX, blY), edge(trX, trY, brX, brY))
            }
            outWidth = w
            outHeight = h
        } finally {
            sample.recycle()
        }
        if (outWidth <= 0.0 || outHeight <= 0.0) return null
        val aspect = (outWidth * layer.crop.width) / (outHeight * layer.crop.height)
        return aspect.takeIf { it.isFinite() && it > 0.0 }
    }

    // Page setup ---------------------------------------------------------

    fun applyPaperPreset(preset: PaperPreset) {
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.updatePage(pageIdx) { page ->
                page.copy(size = if (page.size.isLandscape) preset.pageSize.landscape() else preset.pageSize.portrait())
            }
        }
    }

    fun setPageLandscape(landscape: Boolean) {
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.updatePage(pageIdx) { page ->
                page.copy(size = if (landscape) page.size.landscape() else page.size.portrait())
            }
        }
    }

    /**
     * Sets an arbitrary custom paper/photo sheet size in millimetres for the
     * current page. Export, share and print read the page size from the
     * document, so the custom size is honoured everywhere automatically.
     */
    fun setCustomPageSize(widthMm: Double, heightMm: Double) {
        if (!widthMm.isFinite() || !heightMm.isFinite() ||
            widthMm !in MIN_CUSTOM_PAGE_MM..MAX_CUSTOM_PAGE_MM ||
            heightMm !in MIN_CUSTOM_PAGE_MM..MAX_CUSTOM_PAGE_MM
        ) {
            notify(
                "Enter width and height between ${MIN_CUSTOM_PAGE_MM.toInt()} and " +
                    "${MAX_CUSTOM_PAGE_MM.toInt()} mm.",
            )
            return
        }
        val roundedW = kotlin.math.round(widthMm * 10.0) / 10.0
        val roundedH = kotlin.math.round(heightMm * 10.0) / 10.0
        val pageIdx = _ui.value.pageIndex
        val changed = commit { proj ->
            proj.updatePage(pageIdx) { page ->
                page.copy(size = PageSize(roundedW, roundedH))
            }
        }
        if (changed) {
            notify("Page size set to ${formatPageMm(roundedW)} × ${formatPageMm(roundedH)} mm.")
        }
    }

    fun setPageBackground(colorArgb: Int) {
        val pageIdx = _ui.value.pageIndex
        commit { proj ->
            proj.updatePage(pageIdx) { page -> page.copy(backgroundColorArgb = colorArgb) }
        }
    }

    // Project ------------------------------------------------------------

    fun renameProject(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        commit { proj -> proj.copy(name = trimmed) }
    }

    // Camera -------------------------------------------------------------

    fun createCameraCaptureFile(): File? = try {
        val dir = projectFiles.stagingDir()
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create staging folder")
        File(dir, "capture-${UUID.randomUUID()}.jpg").apply {
            if (!createNewFile()) throw IOException("Cannot create capture file")
        }
    } catch (_: Exception) {
        notify("Could not prepare the camera on this device.")
        null
    }

    // Helpers ------------------------------------------------------------

    private fun Project.replaceLayer(pageIndex: Int, layerId: String, transform: (Layer) -> Layer): Project =
        updatePage(pageIndex) { page ->
            if (page.layers.none { it.id == layerId }) page
            else page.copy(layers = page.layers.map { if (it.id == layerId) transform(it) else it })
        }

    private fun fitTransformToPage(transform: LayerTransform, pageSize: PageSize): LayerTransform {
        var width = transform.widthMm
        var height = transform.heightMm
        if (width > pageSize.widthMm || height > pageSize.heightMm) {
            val scale = min(pageSize.widthMm / width, pageSize.heightMm / height) * 0.96
            width *= scale
            height *= scale
        }
        val halfW = width / 2.0
        val halfH = height / 2.0
        val cx = transform.centerXmm.coerceIn(halfW, max(halfW, pageSize.widthMm - halfW))
        val cy = transform.centerYmm.coerceIn(halfH, max(halfH, pageSize.heightMm - halfH))
        return LayerTransform(
            xMm = cx - halfW,
            yMm = cy - halfH,
            widthMm = width,
            heightMm = height,
            rotationDeg = transform.rotationDeg,
        )
    }

    private fun copyLayerWithNewId(layer: Layer, pageSize: PageSize): Layer {
        val t = layer.transform
        val newX = (t.xMm + DUPLICATE_OFFSET_MM).coerceIn(-t.widthMm * 0.8, pageSize.widthMm - t.widthMm * 0.2)
        val newY = (t.yMm + DUPLICATE_OFFSET_MM).coerceIn(-t.heightMm * 0.8, pageSize.heightMm - t.heightMm * 0.2)
        val newTransform = t.copy(xMm = newX, yMm = newY)
        val newName = (layer.name + " copy").take(40)
        val newId = newDocumentId()
        return when (layer) {
            is ImageLayer -> layer.copy(id = newId, name = newName, transform = newTransform)
            is TextLayer -> layer.copy(id = newId, name = newName, transform = newTransform)
            is ShapeLayer -> layer.copy(id = newId, name = newName, transform = newTransform)
            is InkLayer -> layer.copy(id = newId, name = newName, transform = newTransform)
        }
    }

    private companion object {
        const val PREVIEW_WIDTH_PX = 900
        const val PREVIEW_DEBOUNCE_MS = 20L
        const val PERSIST_DEBOUNCE_MS = 120L
        const val MAX_UNDO = 40
        const val SAMPLE_DECODE_DIM = 512
        const val ASPECT_SAMPLE_DIM = 512
        const val QR_PNG_SIZE = 768
        const val DUPLICATE_OFFSET_MM = 4.0
        const val MIN_CUSTOM_PAGE_MM = 20.0
        const val MAX_CUSTOM_PAGE_MM = 2000.0
    }
}

/**
 * True when this image layer is placed on the given template frame. Exact fits
 * match within 0.25 mm; a photo the user nudged or resized inside the frame
 * still counts as the frame's photo when its centre stays in the frame and it
 * overlaps at least half of the frame area (so Template frames controls stay
 * available instead of vanishing after the first pinch or drag).
 */
internal fun ImageLayer.occupiesSlot(slot: PageSlot): Boolean {
    val a = transform
    val b = slot.transform
    val tolerance = 0.25
    if (abs(a.xMm - b.xMm) <= tolerance &&
        abs(a.yMm - b.yMm) <= tolerance &&
        abs(a.widthMm - b.widthMm) <= tolerance &&
        abs(a.heightMm - b.heightMm) <= tolerance
    ) {
        return true
    }
    if (a.widthMm <= 0.0 || a.heightMm <= 0.0 || b.widthMm <= 0.0 || b.heightMm <= 0.0) return false
    val centerX = a.xMm + a.widthMm / 2.0
    val centerY = a.yMm + a.heightMm / 2.0
    val centerInside = centerX in (b.xMm - b.widthMm * 0.1)..(b.xMm + b.widthMm * 1.1) &&
        centerY in (b.yMm - b.heightMm * 0.1)..(b.yMm + b.heightMm * 1.1)
    if (!centerInside) return false
    val overlapW = minOf(a.xMm + a.widthMm, b.xMm + b.widthMm) - maxOf(a.xMm, b.xMm)
    val overlapH = minOf(a.yMm + a.heightMm, b.yMm + b.heightMm) - maxOf(a.yMm, b.yMm)
    val overlapArea = maxOf(0.0, overlapW) * maxOf(0.0, overlapH)
    return overlapArea >= b.widthMm * b.heightMm * 0.5
}

internal fun ImageLayer.occupiesAnySlot(slots: List<PageSlot>): Boolean = slots.any { occupiesSlot(it) }

internal fun formatPageMm(value: Double): String {
    val rounded = kotlin.math.round(value * 10.0) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString()
    else String.format(java.util.Locale.US, "%.1f", rounded)
}

private fun Layer.withTransform(transform: LayerTransform): Layer = when (this) {
    is ImageLayer -> copy(transform = transform)
    is TextLayer -> copy(transform = transform)
    is ShapeLayer -> copy(transform = transform)
    is InkLayer -> copy(transform = transform)
}

private fun Layer.withCommon(
    visible: Boolean = this.visible,
    opacity: Float = this.opacity,
    name: String = this.name,
): Layer = when (this) {
    is ImageLayer -> copy(visible = visible, opacity = opacity, name = name)
    is TextLayer -> copy(visible = visible, opacity = opacity, name = name)
    is ShapeLayer -> copy(visible = visible, opacity = opacity, name = name)
    is InkLayer -> copy(visible = visible, opacity = opacity, name = name)
}
