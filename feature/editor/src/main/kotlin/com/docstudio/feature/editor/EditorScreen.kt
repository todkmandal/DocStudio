package com.docstudio.feature.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.designsystem.components.DocEmptyState
import com.docstudio.core.model.CropRect
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.InkLayer
import com.docstudio.core.model.Layer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.NormalizedPoint
import com.docstudio.core.model.Page
import com.docstudio.core.model.PagePoint
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.PaperPreset
import com.docstudio.core.model.PerspectiveQuad
import com.docstudio.core.model.ShapeKind
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.FontFamily
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer
import com.docstudio.core.model.containsPagePoint
import com.docstudio.core.model.localToPage
import com.docstudio.core.model.pageToLocal
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun EditorScreen(
    projectId: String,
    onBack: () -> Unit,
    onExport: (pageIndex: Int) -> Unit,
    onPrintPreview: (pageIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EditorViewModel = hiltViewModel(),
) {
    LaunchedEffect(projectId) { viewModel.load(projectId) }
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val drawState = remember { DrawGestureState() }

    var textDialog by remember { mutableStateOf<TextDialogState?>(null) }
    var shapeDialog by remember { mutableStateOf(false) }
    var qrDialog by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    var pendingCapture by remember { mutableStateOf<File?>(null) }
    var replacePhotoTarget by remember { mutableStateOf<String?>(null) }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = replacePhotoTarget
        replacePhotoTarget = null
        if (uri != null) {
            if (target != null) viewModel.replaceSlotPhotoFromUri(uri, target) else viewModel.addImageFromUri(uri)
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = pendingCapture
        pendingCapture = null
        if (file != null) viewModel.handleCameraResult(file, success)
    }
    val documentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importDocumentFromUri(uri)
    }
    val launchDocument: () -> Unit = {
        try {
            documentLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.oasis.opendocument.presentation",
                ),
            )
        } catch (_: Exception) {
            viewModel.showMessage("No document picker is available on this device.")
        }
    }

    val launchGallery: () -> Unit = {
        try {
            galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            viewModel.showMessage("No gallery app is available on this device.")
        }
    }
    val launchCamera: () -> Unit = {
        val file = viewModel.createCameraCaptureFile()
        if (file != null) {
            pendingCapture = file
            try {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                cameraLauncher.launch(uri)
            } catch (_: Exception) {
                pendingCapture = null
                file.delete()
                viewModel.showMessage("No camera app is available on this device.")
            }
        }
    }

    val startDraw = {
        drawState.clear()
        viewModel.setDrawColor(0xFF111827.toInt())
        viewModel.setDrawWidth(1.2)
        viewModel.startDraw()
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.flushPendingEdits() }
    }

    BackHandler(enabled = ui.loadState == EditorLoadState.CONTENT) {
        when {
            ui.panel != null -> viewModel.closePanel()
            ui.mode == EditorMode.DRAW -> {
                drawState.clear()
                viewModel.cancelDraw()
            }
            ui.mode == EditorMode.CROP -> viewModel.cancelCrop()
            ui.mode == EditorMode.PERSPECTIVE -> viewModel.cancelPerspective()
            ui.selectedLayerId != null -> viewModel.clearSelection()
            else -> {
                viewModel.flushPendingEdits()
                onBack()
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            EditorTopBar(
                ui = ui,
                onBack = {
                    viewModel.flushPendingEdits()
                    onBack()
                },
                onRename = { renameDialog = true },
                onUndo = viewModel::undo,
                onRedo = viewModel::redo,
                onExport = {
                    viewModel.flushPendingEdits()
                    onExport(viewModel.ui.value.pageIndex)
                },
                onPrint = {
                    viewModel.flushPendingEdits()
                    onPrintPreview(viewModel.ui.value.pageIndex)
                },
            )
        },
        bottomBar = {
            if (ui.loadState == EditorLoadState.CONTENT && ui.page != null) {
                val panel = ui.panel
                if (panel != null) {
                    // Tool panels dock below the canvas instead of covering it,
                    // so the live preview always stays visible while editing.
                    EditorPanelDock {
                        EditorPanelHost(
                            panel = panel,
                            ui = ui,
                            viewModel = viewModel,
                            onGallery = launchGallery,
                            onCamera = launchCamera,
                            onReplacePhoto = { image ->
                                replacePhotoTarget = image.id
                                launchGallery()
                            },
                            onEditText = { layer ->
                                textDialog = TextDialogState(
                                    layerId = layer.id,
                                    text = layer.text,
                                    fontSizePt = layer.fontSizePt,
                                    colorArgb = layer.colorArgb,
                                    bold = layer.bold,
                                    italic = layer.italic,
                                    alignment = layer.alignment,
                                    fontFamily = layer.fontFamily,
                                )
                            },
                            onAddText = {
                                textDialog = TextDialogState(
                                    layerId = null,
                                    text = "",
                                    fontSizePt = 16f,
                                    colorArgb = 0xFF111827.toInt(),
                                    bold = false,
                                    italic = false,
                                    alignment = TextAlignment.START,
                                    fontFamily = FontFamily.SANS,
                                )
                            },
                            onAddShape = { shapeDialog = true },
                            onAddQr = { qrDialog = true },
                            onStartDraw = startDraw,
                            onDocument = launchDocument,
                        )
                    }
                } else {
                    EditorBottomBar(
                        ui = ui,
                        viewModel = viewModel,
                        drawState = drawState,
                        onStartDraw = startDraw,
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (ui.loadState) {
                EditorLoadState.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                EditorLoadState.ERROR -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DocEmptyState(
                        icon = Icons.Rounded.Description,
                        title = "Project unavailable",
                        description = ui.errorMessage ?: "This project could not be opened.",
                        action = {
                            Button(onClick = onBack) { Text("Go back") }
                        },
                    )
                }

                EditorLoadState.CONTENT -> {
                    val page = ui.page
                    if (page != null) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            EditorCanvas(
                                ui = ui,
                                page = page,
                                viewModel = viewModel,
                                drawState = drawState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                            if (ui.isBusy) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.25f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ dialogs
    textDialog?.let { dialogState ->
        TextLayerDialog(
            state = dialogState,
            onDismiss = { textDialog = null },
            onConfirm = { text, sizePt, color, bold, italic, alignment, fontFamily ->
                textDialog = null
                if (dialogState.layerId == null) {
                    viewModel.addTextLayer(text, sizePt, color, bold, italic, alignment, fontFamily)
                } else {
                    viewModel.applyTextEdit(text, sizePt, color, bold, italic, alignment, fontFamily)
                }
            },
        )
    }

    if (shapeDialog) {
        ShapeDialog(
            onDismiss = { shapeDialog = false },
            onConfirm = { kind, color ->
                shapeDialog = false
                viewModel.addShapeLayer(kind, color)
            },
        )
    }

    if (qrDialog) {
        QrDialog(
            onDismiss = { qrDialog = false },
            onConfirm = { content ->
                qrDialog = false
                viewModel.addQrCode(content)
            },
        )
    }

    if (renameDialog) {
        RenameDialog(
            currentName = ui.projectName,
            onDismiss = { renameDialog = false },
            onConfirm = { name ->
                renameDialog = false
                viewModel.renameProject(name)
            },
        )
    }
}

// ------------------------------------------------------------------ panels

@Composable
private fun EditorPanelHost(
    panel: EditorPanel,
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onReplacePhoto: (ImageLayer) -> Unit,
    onEditText: (TextLayer) -> Unit,
    onAddText: () -> Unit,
    onAddShape: () -> Unit,
    onAddQr: () -> Unit,
    onStartDraw: () -> Unit,
    onDocument: () -> Unit = {},
) {
    when (panel) {
        EditorPanel.ADD -> AddPanel(
            onDismiss = viewModel::closePanel,
            onGallery = onGallery,
            onCamera = onCamera,
            onText = onAddText,
            onShape = onAddShape,
            onQr = onAddQr,
            onDraw = onStartDraw,
            onSticker = viewModel::addSticker,
            onDocument = onDocument,
        )

        EditorPanel.ADJUST -> AdjustPanel(
            ui = ui,
            viewModel = viewModel,
            onEditText = onEditText,
            onDismiss = viewModel::closePanel,
            onReplacePhoto = onReplacePhoto,
        )

        EditorPanel.ROTATE -> RotatePanel(ui = ui, viewModel = viewModel, onDismiss = viewModel::closePanel)

        EditorPanel.BACKGROUND -> BackgroundPanel(ui = ui, viewModel = viewModel, onDismiss = viewModel::closePanel)

        EditorPanel.LAYERS -> LayersPanel(ui = ui, viewModel = viewModel, onDismiss = viewModel::closePanel)

        EditorPanel.PAGE -> PageSetupPanel(ui = ui, viewModel = viewModel, onDismiss = viewModel::closePanel)
    }
}

// ------------------------------------------------------------------ state

/** Drawing strokes collected in the current draw session (page millimetres). */
class DrawGestureState {
    var strokes by mutableStateOf<List<List<PagePoint>>>(emptyList())
    var active by mutableStateOf<List<PagePoint>>(emptyList())

    fun clear() {
        strokes = emptyList()
        active = emptyList()
    }

    val hasContent: Boolean get() = strokes.isNotEmpty() || active.isNotEmpty()
}

private data class TextDialogState(
    val layerId: String?,
    val text: String,
    val fontSizePt: Float,
    val colorArgb: Int,
    val bold: Boolean,
    val italic: Boolean,
    val alignment: TextAlignment,
    val fontFamily: FontFamily = FontFamily.SANS,
)

// --------------------------------------------------------------- top bar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTopBar(
    ui: EditorUiState,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onExport: () -> Unit,
    onPrint: () -> Unit,
) {
    val ready = ui.loadState == EditorLoadState.CONTENT
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
            }
        },
        title = {
            if (ready) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRename)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = ui.projectName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Rename project",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = if (ui.isSaving) "Saving…" else "Saved on device",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text("DocStudio", fontWeight = FontWeight.SemiBold)
            }
        },
        actions = {
            if (ready) {
                IconButton(onClick = onUndo, enabled = ui.canUndo) {
                    Icon(Icons.Rounded.Undo, contentDescription = "Undo")
                }
                IconButton(onClick = onRedo, enabled = ui.canRedo) {
                    Icon(Icons.Rounded.Redo, contentDescription = "Redo")
                }
                IconButton(onClick = onPrint) {
                    Icon(Icons.Rounded.Print, contentDescription = "Print preview")
                }
                IconButton(onClick = onExport) {
                    Icon(Icons.Rounded.Share, contentDescription = "Export and share")
                }
            }
        },
    )
}

// ----------------------------------------------------------------- canvas

private class PageViewport(
    val rect: Rect,
    val pxPerMm: Float,
    val page: Page,
) {
    fun pageToPx(point: PagePoint): Offset =
        Offset(rect.left + (point.xMm * pxPerMm).toFloat(), rect.top + (point.yMm * pxPerMm).toFloat())

    fun pxToPage(offset: Offset): PagePoint =
        PagePoint((offset.x - rect.left) / pxPerMm.toDouble(), (offset.y - rect.top) / pxPerMm.toDouble())

    fun layerCorner(transform: LayerTransform, fractionX: Double, fractionY: Double): Offset {
        val p = transform.localToPage(fractionX, fractionY)
        return pageToPx(p)
    }
}

private fun pageViewport(
    container: IntSize,
    page: Page,
    zoom: Float = 1f,
    panXmm: Float = 0f,
    panYmm: Float = 0f,
): PageViewport {
    val cw = container.width.toFloat()
    val ch = container.height.toFloat()
    val wMm = page.size.widthMm.toFloat()
    val hMm = page.size.heightMm.toFloat()
    val scale = min(cw / wMm, ch / hMm) * zoom.coerceAtLeast(1f)
    val w = wMm * scale
    val h = hMm * scale
    val left = (cw - w) / 2f + panXmm * scale
    val top = (ch - h) / 2f + panYmm * scale
    return PageViewport(Rect(left, top, left + w, top + h), scale, page)
}

private fun cropCornerFractions(crop: CropRect): List<Pair<Float, Float>> = listOf(
    crop.left to crop.top,
    crop.right to crop.top,
    crop.right to crop.bottom,
    crop.left to crop.bottom,
)

private fun quadCornerFractions(quad: PerspectiveQuad): List<Pair<Float, Float>> = listOf(
    quad.topLeft.x to quad.topLeft.y,
    quad.topRight.x to quad.topRight.y,
    quad.bottomRight.x to quad.bottomRight.y,
    quad.bottomLeft.x to quad.bottomLeft.y,
)

private fun nearestHandleIndex(
    corners: List<Pair<Float, Float>>,
    transform: LayerTransform,
    viewport: PageViewport,
    touch: Offset,
    maxDistancePx: Float,
): Int {
    var bestIndex = -1
    var bestDistance = maxDistancePx
    corners.forEachIndexed { index, (fx, fy) ->
        val position = viewport.layerCorner(transform, fx.toDouble(), fy.toDouble())
        val distance = hypot(position.x - touch.x, position.y - touch.y)
        if (distance <= bestDistance) {
            bestDistance = distance
            bestIndex = index
        }
    }
    return bestIndex
}

private const val MIN_CROP_SIZE = 0.05f

private fun adjustCrop(crop: CropRect, handle: Int, fx: Float, fy: Float): CropRect = when (handle) {
    0 -> CropRect(
        left = fx.coerceAtMost(crop.right - MIN_CROP_SIZE).coerceIn(0f, 1f),
        top = fy.coerceAtMost(crop.bottom - MIN_CROP_SIZE).coerceIn(0f, 1f),
        right = crop.right,
        bottom = crop.bottom,
    )
    1 -> CropRect(
        left = crop.left,
        top = fy.coerceAtMost(crop.bottom - MIN_CROP_SIZE).coerceIn(0f, 1f),
        right = fx.coerceAtLeast(crop.left + MIN_CROP_SIZE).coerceIn(0f, 1f),
        bottom = crop.bottom,
    )
    2 -> CropRect(
        left = crop.left,
        top = crop.top,
        right = fx.coerceAtLeast(crop.left + MIN_CROP_SIZE).coerceIn(0f, 1f),
        bottom = fy.coerceAtLeast(crop.top + MIN_CROP_SIZE).coerceIn(0f, 1f),
    )
    3 -> CropRect(
        left = fx.coerceAtMost(crop.right - MIN_CROP_SIZE).coerceIn(0f, 1f),
        top = crop.top,
        right = crop.right,
        bottom = fy.coerceAtLeast(crop.top + MIN_CROP_SIZE).coerceIn(0f, 1f),
    )
    else -> crop
}

private fun Modifier.selectModeGestures(viewModel: EditorViewModel): Modifier =
    this.pointerInput(Unit) {
        detectTapGestures { offset ->
            val state = viewModel.ui.value
            val page = state.page ?: return@detectTapGestures
            if (state.mode != EditorMode.SELECT) return@detectTapGestures
            val vp = pageViewport(size, page)
            val point = vp.pxToPage(offset)
            viewModel.selectLayerAt(point.xMm, point.yMm)
        }
    }.pointerInput(Unit) {
        var draggingId: String? = null
        detectDragGestures(
            onDragStart = { offset ->
                draggingId = null
                val state = viewModel.ui.value
                val page = state.page
                if (state.mode == EditorMode.SELECT && page != null) {
                    val vp = pageViewport(size, page)
                    val point = vp.pxToPage(offset)
                    val selected = state.selectedLayer
                    if (selected != null && selected.visible && selected.transform.containsPagePoint(point.xMm, point.yMm)) {
                        draggingId = selected.id
                    } else {
                        val hit = viewModel.layerAt(point.xMm, point.yMm)
                        if (hit != null) {
                            viewModel.selectLayer(hit)
                            draggingId = hit
                        } else {
                            viewModel.clearSelection()
                        }
                    }
                }
            },
            onDrag = { change, dragAmount ->
                change.consume()
                val id = draggingId ?: return@detectDragGestures
                val state = viewModel.ui.value
                val page = state.page ?: return@detectDragGestures
                val vp = pageViewport(size, page)
                viewModel.moveLayerBy(
                    id,
                    (dragAmount.x / vp.pxPerMm).toDouble(),
                    (dragAmount.y / vp.pxPerMm).toDouble(),
                )
            },
            onDragEnd = {
                draggingId = null
                viewModel.commitEdit()
            },
            onDragCancel = {
                draggingId = null
                viewModel.commitEdit()
            },
        )
    }

private fun Modifier.cropModeGestures(viewModel: EditorViewModel): Modifier =
    this
        .pointerInput(Unit) {
            // Two-finger pinch zooms (and pans) the crop preview so even small
            // photos can be trimmed accurately.
            detectTransformGestures { _, pan, zoomChange, _ ->
                val state = viewModel.ui.value
                if (state.mode != EditorMode.CROP) return@detectTransformGestures
                val page = state.page ?: return@detectTransformGestures
                val newZoom = (state.cropZoom * zoomChange).coerceIn(1f, 6f)
                val vp = pageViewport(size, page, newZoom, state.cropPanX, state.cropPanY)
                viewModel.setCropView(
                    newZoom,
                    state.cropPanX + pan.x / vp.pxPerMm,
                    state.cropPanY + pan.y / vp.pxPerMm,
                )
            }
        }
        .pointerInput(Unit) {
            var handle = -1
            detectDragGestures(
                onDragStart = { offset ->
                    handle = -1
                    val state = viewModel.ui.value
                    val layer = state.selectedLayer as? ImageLayer
                    val page = state.page
                    if (state.mode == EditorMode.CROP && layer != null && page != null) {
                        val vp = pageViewport(size, page, state.cropZoom, state.cropPanX, state.cropPanY)
                        handle = nearestHandleIndex(
                            corners = cropCornerFractions(layer.crop),
                            transform = layer.transform,
                            viewport = vp,
                            touch = offset,
                            maxDistancePx = 44.dp.toPx(),
                        )
                    }
                },
                onDrag = { change, _ ->
                    val active = handle
                    if (active < 0) return@detectDragGestures
                    change.consume()
                    val state = viewModel.ui.value
                    val layer = state.selectedLayer as? ImageLayer ?: return@detectDragGestures
                    val page = state.page ?: return@detectDragGestures
                    val vp = pageViewport(size, page, state.cropZoom, state.cropPanX, state.cropPanY)
                    val point = vp.pxToPage(change.position)
                    val (fx, fy) = layer.transform.pageToLocal(point.xMm, point.yMm)
                    viewModel.updateCrop(
                        adjustCrop(
                            crop = layer.crop,
                            handle = active,
                            fx = fx.toFloat().coerceIn(0f, 1f),
                            fy = fy.toFloat().coerceIn(0f, 1f),
                        ),
                    )
                },
                onDragEnd = { handle = -1 },
                onDragCancel = { handle = -1 },
            )
        }

private fun Modifier.perspectiveModeGestures(viewModel: EditorViewModel): Modifier =
    this.pointerInput(Unit) {
        var handle = -1
        detectDragGestures(
            onDragStart = { offset ->
                handle = -1
                val state = viewModel.ui.value
                val layer = state.selectedLayer as? ImageLayer
                val page = state.page
                if (state.mode == EditorMode.PERSPECTIVE && layer != null && page != null) {
                    val vp = pageViewport(size, page)
                    val quad = state.perspectiveDraft ?: PerspectiveQuad()
                    handle = nearestHandleIndex(
                        corners = quadCornerFractions(quad),
                        transform = layer.transform,
                        viewport = vp,
                        touch = offset,
                        maxDistancePx = 32.dp.toPx(),
                    )
                }
            },
            onDrag = { change, _ ->
                val active = handle
                if (active < 0) return@detectDragGestures
                change.consume()
                val state = viewModel.ui.value
                val layer = state.selectedLayer as? ImageLayer ?: return@detectDragGestures
                val page = state.page ?: return@detectDragGestures
                val vp = pageViewport(size, page)
                val point = vp.pxToPage(change.position)
                val (fx, fy) = layer.transform.pageToLocal(point.xMm, point.yMm)
                viewModel.updatePerspectiveCorner(
                    active,
                    NormalizedPoint(fx.toFloat().coerceIn(0f, 1f), fy.toFloat().coerceIn(0f, 1f)),
                )
            },
            onDragEnd = { handle = -1 },
            onDragCancel = { handle = -1 },
        )
    }

private const val MIN_STROKE_STEP_MM = 0.35

private fun Modifier.drawModeGestures(
    viewModel: EditorViewModel,
    drawState: DrawGestureState,
): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val state = viewModel.ui.value
        val page = state.page
        if (state.mode != EditorMode.DRAW || page == null) {
            // Not drawing: let the gesture drain without consuming anything.
            return@awaitEachGesture
        }
        val vp = pageViewport(size, page)
        drawState.active = listOf(vp.pxToPage(down.position))
        down.consume()
        drag(down.id) { change ->
            val point = vp.pxToPage(change.position)
            val last = drawState.active.lastOrNull()
            if (last == null || hypot(point.xMm - last.xMm, point.yMm - last.yMm) >= MIN_STROKE_STEP_MM) {
                drawState.active = drawState.active + point
            }
            change.consume()
        }
        val finished = drawState.active
        if (finished.isNotEmpty()) {
            drawState.strokes = drawState.strokes + listOf(finished)
        }
        drawState.active = emptyList()
    }
}

@Composable
private fun EditorCanvas(
    ui: EditorUiState,
    page: Page,
    viewModel: EditorViewModel,
    drawState: DrawGestureState,
    modifier: Modifier = Modifier,
) {
    val selectionColor = MaterialTheme.colorScheme.primary
    val schemeSurfaceVariant = MaterialTheme.colorScheme.surfaceVariant

    // Remembered so recompositions during a drag never recreate the pointer input
    // handlers; the handlers always read the latest state from the ViewModel.
    val selectModifier = remember(viewModel) { Modifier.selectModeGestures(viewModel) }
    val cropModifier = remember(viewModel) { Modifier.cropModeGestures(viewModel) }
    val perspectiveModifier = remember(viewModel) { Modifier.perspectiveModeGestures(viewModel) }
    val drawModifier = remember(viewModel, drawState) { Modifier.drawModeGestures(viewModel, drawState) }
    val gestureModifier = when (ui.mode) {
        EditorMode.SELECT -> selectModifier
        EditorMode.CROP -> cropModifier
        EditorMode.PERSPECTIVE -> perspectiveModifier
        EditorMode.DRAW -> drawModifier
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(schemeSurfaceVariant.copy(alpha = 0.55f)),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier),
        ) {
            val vp = pageViewport(
                IntSize(size.width.roundToInt(), size.height.roundToInt()),
                page,
                zoom = if (ui.mode == EditorMode.CROP) ui.cropZoom else 1f,
                panXmm = if (ui.mode == EditorMode.CROP) ui.cropPanX else 0f,
                panYmm = if (ui.mode == EditorMode.CROP) ui.cropPanY else 0f,
            )
            val pr = vp.rect
            // Soft shadow under the sheet of paper.
            drawRect(
                color = Color.Black.copy(alpha = 0.14f),
                topLeft = Offset(pr.left + 3.dp.toPx(), pr.top + 4.dp.toPx()),
                size = pr.size,
            )
            val preview = ui.preview
            if (preview != null && !preview.isRecycled) {
                drawImage(
                    image = preview.asImageBitmap(),
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(preview.width, preview.height),
                    dstOffset = IntOffset(pr.left.roundToInt(), pr.top.roundToInt()),
                    dstSize = IntSize(
                        pr.width.roundToInt().coerceAtLeast(1),
                        pr.height.roundToInt().coerceAtLeast(1),
                    ),
                    filterQuality = FilterQuality.Medium,
                )
            }
            drawRect(
                color = Color.Black.copy(alpha = 0.22f),
                topLeft = pr.topLeft,
                size = pr.size,
                style = Stroke(width = 1.dp.toPx()),
            )

            when (ui.mode) {
                EditorMode.SELECT -> {
                    val layer = ui.selectedLayer
                    if (layer != null) {
                        val t = layer.transform
                        val corners = listOf(
                            vp.layerCorner(t, 0.0, 0.0),
                            vp.layerCorner(t, 1.0, 0.0),
                            vp.layerCorner(t, 1.0, 1.0),
                            vp.layerCorner(t, 0.0, 1.0),
                        )
                        drawPath(
                            path = polygonPath(corners),
                            color = selectionColor,
                            style = Stroke(
                                width = 2.dp.toPx(),
                                join = StrokeJoin.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f)),
                            ),
                        )
                        corners.forEach { corner ->
                            drawCircle(color = Color.White, radius = 5.dp.toPx(), center = corner)
                            drawCircle(
                                color = selectionColor,
                                radius = 5.dp.toPx(),
                                center = corner,
                                style = Stroke(2.dp.toPx()),
                            )
                        }
                    }
                }

                EditorMode.CROP -> {
                    val layer = ui.selectedLayer as? ImageLayer
                    if (layer != null) {
                        val c = layer.crop
                        val corners = listOf(
                            vp.layerCorner(layer.transform, c.left.toDouble(), c.top.toDouble()),
                            vp.layerCorner(layer.transform, c.right.toDouble(), c.top.toDouble()),
                            vp.layerCorner(layer.transform, c.right.toDouble(), c.bottom.toDouble()),
                            vp.layerCorner(layer.transform, c.left.toDouble(), c.bottom.toDouble()),
                        )
                        val cropPath = polygonPath(corners)
                        val scrim = Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(pr)
                            addPath(cropPath)
                        }
                        drawPath(scrim, color = Color.Black.copy(alpha = 0.5f))
                        // Rule-of-thirds guide lines inside the crop area.
                        val guideColor = Color.White.copy(alpha = 0.55f)
                        for (i in 1..2) {
                            val f = i / 3f
                            drawLine(
                                color = guideColor,
                                start = lerp(corners[0], corners[1], f),
                                end = lerp(corners[3], corners[2], f),
                                strokeWidth = 1.dp.toPx(),
                            )
                            drawLine(
                                color = guideColor,
                                start = lerp(corners[0], corners[3], f),
                                end = lerp(corners[1], corners[2], f),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                        drawPath(
                            path = cropPath,
                            color = Color.White,
                            style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round),
                        )
                        corners.forEach { corner ->
                            drawCircle(color = selectionColor, radius = 10.dp.toPx(), center = corner)
                            drawCircle(
                                color = Color.White,
                                radius = 10.dp.toPx(),
                                center = corner,
                                style = Stroke(2.5.dp.toPx()),
                            )
                        }
                    }
                }

                EditorMode.PERSPECTIVE -> {
                    val layer = ui.selectedLayer as? ImageLayer
                    if (layer != null) {
                        val quad = ui.perspectiveDraft ?: PerspectiveQuad()
                        val corners = quadCornerFractions(quad).map { (fx, fy) ->
                            vp.layerCorner(layer.transform, fx.toDouble(), fy.toDouble())
                        }
                        drawPath(
                            path = polygonPath(corners),
                            color = selectionColor,
                            style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round),
                        )
                        corners.forEach { corner ->
                            drawCircle(color = Color.White, radius = 11.dp.toPx(), center = corner)
                            drawCircle(
                                color = selectionColor,
                                radius = 11.dp.toPx(),
                                center = corner,
                                style = Stroke(2.5.dp.toPx()),
                            )
                        }
                    }
                }

                EditorMode.DRAW -> {
                    val strokeWidthPx = (ui.drawWidthMm * vp.pxPerMm).toFloat().coerceAtLeast(2.dp.toPx())
                    val inkColor = Color(ui.drawColorArgb)
                    val allStrokes = drawState.strokes + listOf(drawState.active)
                    allStrokes.forEach { stroke ->
                        if (stroke.isEmpty()) return@forEach
                        if (stroke.size == 1) {
                            val p = vp.pageToPx(stroke.first())
                            drawCircle(color = inkColor, radius = strokeWidthPx / 2f, center = p)
                        } else {
                            val path = Path().apply {
                                val first = vp.pageToPx(stroke.first())
                                moveTo(first.x, first.y)
                                for (index in 1 until stroke.size) {
                                    val p = vp.pageToPx(stroke[index])
                                    lineTo(p.x, p.y)
                                }
                            }
                            drawPath(
                                path = path,
                                color = inkColor,
                                style = Stroke(
                                    width = strokeWidthPx,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // Paper info chip.
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
            tonalElevation = 2.dp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp),
        ) {
            Text(
                text = pageLabel(page.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        // Mode hint.
        val hint = when (ui.mode) {
            EditorMode.CROP -> "Pinch karke zoom karo, corner drag karke trim karo · Apply to keep"
            EditorMode.PERSPECTIVE -> "Drag the 4 corners onto the document edges"
            EditorMode.DRAW -> "Draw with your finger, then tap Done"
            EditorMode.SELECT -> if (ui.selectedLayerId == null) "Tap a layer to select · drag to move" else null
        }
        if (hint != null) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.68f),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        if (ui.preview == null) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }
    }
}

private fun polygonPath(points: List<Offset>): Path = Path().apply {
    if (points.isEmpty()) return@apply
    moveTo(points.first().x, points.first().y)
    for (index in 1 until points.size) {
        lineTo(points[index].x, points[index].y)
    }
    close()
}

private fun pageLabel(size: PageSize): String {
    val preset = PaperPreset.entries.firstOrNull { preset ->
        val a = size.portrait()
        val b = preset.pageSize.portrait()
        abs(a.widthMm - b.widthMm) < 0.6 && abs(a.heightMm - b.heightMm) < 0.6
    }
    val dims = String.format(Locale.US, "%.0f × %.0f mm", size.widthMm, size.heightMm)
    return if (preset != null) {
        val name = when (preset) {
            PaperPreset.A3 -> "A3"
            PaperPreset.A4 -> "A4"
            PaperPreset.A5 -> "A5"
            PaperPreset.LETTER -> "Letter"
            PaperPreset.LEGAL -> "Legal"
        }
        "$name · $dims"
    } else {
        "Custom · $dims"
    }
}

// ------------------------------------------------------------- bottom bar

@Composable
private fun EditorBottomBar(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    drawState: DrawGestureState,
    onStartDraw: () -> Unit,
) {
    val selected = ui.selectedLayer
    val selectedImage = selected as? ImageLayer

    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            when (ui.mode) {
                EditorMode.CROP -> ModeActionBar(
                    onCancel = viewModel::cancelCrop,
                    onReset = viewModel::resetCrop,
                    onApply = viewModel::doneCrop,
                    applyLabel = "Apply crop",
                )

                EditorMode.PERSPECTIVE -> ModeActionBar(
                    onCancel = viewModel::cancelPerspective,
                    onReset = viewModel::resetPerspectiveDraft,
                    onApply = viewModel::applyPerspective,
                    applyLabel = "Apply",
                )

                EditorMode.DRAW -> DrawActionBar(
                    ui = ui,
                    viewModel = viewModel,
                    drawState = drawState,
                )

                EditorMode.SELECT -> {
                    if (selected != null) {
                        SelectionBar(
                            layer = selected,
                            viewModel = viewModel,
                        )
                    }
                    EditorToolbar(
                        ui = ui,
                        viewModel = viewModel,
                        selectedLayer = selected,
                        selectedImage = selectedImage,
                        onStartDraw = onStartDraw,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeActionBar(
    onCancel: () -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    applyLabel: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onCancel) { Text("Cancel") }
        TextButton(onClick = onReset) { Text("Reset") }
        Spacer(Modifier.weight(1f))
        Button(onClick = onApply) { Text(applyLabel) }
    }
}

@Composable
private fun SelectionBar(
    layer: Layer,
    viewModel: EditorViewModel,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = layerIcon(layer),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = layer.name,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!layer.visible) {
            Text(
                text = "Hidden",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = viewModel::duplicateSelectedLayer) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate layer", modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = viewModel::deleteSelectedLayer) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete layer", modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = viewModel::clearSelection) {
            Icon(Icons.Rounded.Close, contentDescription = "Deselect", modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun EditorToolbar(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    selectedLayer: Layer?,
    selectedImage: ImageLayer?,
    onStartDraw: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton(Icons.Rounded.Add, "Add", enabled = true) { viewModel.openAddPanel() }
        ToolButton(Icons.Rounded.Tune, "Adjust", enabled = selectedLayer != null) { viewModel.openAdjustPanel() }
        ToolButton(Icons.Rounded.Crop, "Crop", enabled = selectedImage != null) { viewModel.enterCropMode() }
        ToolButton(Icons.Rounded.AutoFixHigh, "Perspective", enabled = selectedImage != null) {
            viewModel.enterPerspectiveMode()
        }
        ToolButton(Icons.Rounded.RotateRight, "Rotate", enabled = selectedImage != null) { viewModel.openRotatePanel() }
        ToolButton(Icons.Rounded.Palette, "Background", enabled = selectedImage != null) {
            viewModel.openBackgroundPanel()
        }
        ToolButton(Icons.Rounded.Draw, "Draw", enabled = true) { onStartDraw() }
        ToolButton(Icons.Rounded.Layers, "Layers", enabled = true) { viewModel.openLayersPanel() }
        ToolButton(Icons.Rounded.Description, "Page", enabled = true) { viewModel.openPagePanel() }
    }
}

@Composable
private fun ToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.32f)
    Column(
        modifier = Modifier
            .widthIn(min = 66.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.size(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
private fun DrawActionBar(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    drawState: DrawGestureState,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ObjectColors.forEach { argb ->
                val selected = ui.drawColorArgb == argb
                val transparent = ((argb ushr 24) and 0xFF) == 0
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (selected) 2.dp else 0.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = CircleShape,
                        )
                        .padding(3.dp)
                        .clip(CircleShape)
                        .background(if (transparent) MaterialTheme.colorScheme.surfaceVariant else Color(argb))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable { viewModel.setDrawColor(argb) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val widths = listOf(0.5 to "Thin", 1.2 to "Medium", 2.5 to "Thick")
            widths.forEach { (width, label) ->
                FilterChip(
                    selected = abs(ui.drawWidthMm - width) < 0.05,
                    onClick = { viewModel.setDrawWidth(width) },
                    label = { Text(label) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { drawState.clear() }, enabled = drawState.hasContent) {
                Text("Clear")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    drawState.clear()
                    viewModel.cancelDraw()
                },
            ) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val strokes = drawState.strokes.toMutableList()
                    if (drawState.active.isNotEmpty()) strokes += drawState.active
                    val color = viewModel.ui.value.drawColorArgb
                    val width = viewModel.ui.value.drawWidthMm
                    drawState.clear()
                    viewModel.addInkStrokes(strokes, color, width)
                },
                enabled = drawState.hasContent,
            ) { Text("Done") }
        }
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
private fun TextLayerDialog(
    state: TextDialogState,
    onDismiss: () -> Unit,
    onConfirm: (text: String, sizePt: Float, colorArgb: Int, bold: Boolean, italic: Boolean, alignment: TextAlignment, fontFamily: FontFamily) -> Unit,
) {
    var text by remember { mutableStateOf(state.text) }
    var sizePt by remember { mutableFloatStateOf(state.fontSizePt.coerceIn(6f, 96f)) }
    var colorArgb by remember { mutableIntStateOf(state.colorArgb) }
    var bold by remember { mutableStateOf(state.bold) }
    var italic by remember { mutableStateOf(state.italic) }
    var alignment by remember { mutableStateOf(state.alignment) }
    var fontFamily by remember { mutableStateOf(state.fontFamily) }
    val isNew = state.layerId == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add text" else "Edit text") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Text") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Font size: ${sizePt.roundToInt()} pt",
                    style = MaterialTheme.typography.labelLarge,
                )
                Slider(
                    value = sizePt,
                    onValueChange = { sizePt = it },
                    valueRange = 6f..96f,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = bold,
                        onClick = { bold = !bold },
                        label = { Text("Bold") },
                    )
                    FilterChip(
                        selected = italic,
                        onClick = { italic = !italic },
                        label = { Text("Italic") },
                    )
                }
                Text("Font", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FontFamily.entries.forEach { option ->
                        FilterChip(
                            selected = fontFamily == option,
                            onClick = { fontFamily = option },
                            label = { Text(option.label) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextAlignment.entries.forEach { option ->
                        FilterChip(
                            selected = alignment == option,
                            onClick = { alignment = option },
                            label = {
                                Text(
                                    when (option) {
                                        TextAlignment.START -> "Left"
                                        TextAlignment.CENTER -> "Center"
                                        TextAlignment.END -> "Right"
                                    },
                                )
                            },
                        )
                    }
                }
                Text("Colour", style = MaterialTheme.typography.labelLarge)
                ColorSwatchRow(
                    colors = ObjectColors,
                    selectedArgb = colorArgb,
                    onSelect = { colorArgb = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text.trimEnd(), sizePt, colorArgb, bold, italic, alignment, fontFamily) },
                enabled = text.isNotBlank(),
            ) { Text(if (isNew) "Add" else "Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ShapeDialog(
    onDismiss: () -> Unit,
    onConfirm: (ShapeKind, Int) -> Unit,
) {
    var kind by remember { mutableStateOf(ShapeKind.RECTANGLE) }
    var colorArgb by remember { mutableIntStateOf(0xFFE5E7EB.toInt()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add shape") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    ShapeKind.entries.forEach { option ->
                        FilterChip(
                            selected = kind == option,
                            onClick = { kind = option },
                            label = {
                                Text(
                                    when (option) {
                                        ShapeKind.RECTANGLE -> "Rectangle"
                                        ShapeKind.ELLIPSE -> "Ellipse"
                                        ShapeKind.LINE -> "Line"
                                        ShapeKind.TRIANGLE -> "Triangle"
                                        ShapeKind.STAR -> "Star"
                                        ShapeKind.ROUNDED_RECTANGLE -> "Rounded"
                                    },
                                )
                            },
                        )
                    }
                }
                Text("Colour", style = MaterialTheme.typography.labelLarge)
                ColorSwatchRow(
                    colors = ObjectColors,
                    selectedArgb = colorArgb,
                    onSelect = { colorArgb = it },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(kind, colorArgb) }) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun QrDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var content by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add QR code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Text or link") },
                    placeholder = { Text("https://example.com") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "The QR code is generated offline on this device and stays editable as a layer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(content) },
                enabled = content.isNotBlank(),
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun RenameDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename project") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(60) },
                label = { Text("Project name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
