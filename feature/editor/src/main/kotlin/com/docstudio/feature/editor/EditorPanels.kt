package com.docstudio.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RotateLeft
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docstudio.core.model.CurvePoints
import com.docstudio.core.model.ImageAdjustments
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.ImageSelection
import com.docstudio.core.model.NormalizedPoint
import com.docstudio.core.model.InkLayer
import com.docstudio.core.model.Layer
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.PageSlot
import com.docstudio.core.model.PaperPreset
import com.docstudio.core.model.ShapeLayer
import com.docstudio.core.model.FontFamily
import com.docstudio.core.model.TextAlignment
import com.docstudio.core.model.TextLayer
import com.docstudio.core.model.templateSlots
import kotlin.math.roundToInt

/** Ink, text and shape colours. */
val ObjectColors: List<Int> = listOf(
    0xFF111827.toInt(), // near black
    0xFF6B7280.toInt(), // grey
    0xFFFFFFFF.toInt(), // white
    0xFFDC2626.toInt(), // red
    0xFFEA580C.toInt(), // orange
    0xFFCA8A04.toInt(), // amber
    0xFF16A34A.toInt(), // green
    0xFF0284C7.toInt(), // sky
    0xFF1D4ED8.toInt(), // blue
    0xFF7C3AED.toInt(), // violet
    0xFFDB2777.toInt(), // pink
    0xFF78350F.toInt(), // brown
)

/** Colours commonly used for passport/ID photo backgrounds and pages. */
val BackgroundColors: List<Int> = listOf(
    0xFFFFFFFF.toInt(), // white
    0xFFDCEBFF.toInt(), // light blue
    0xFFE5E7EB.toInt(), // light grey
    0xFFFFF7E6.toInt(), // cream
    0xFFE3F4E8.toInt(), // light green
    0xFFFFE4E6.toInt(), // light pink
    0xFF2563EB.toInt(), // blue
    0xFFDC2626.toInt(), // red
    0xFF111827.toInt(), // dark
    0x00000000, // transparent
)

private const val LABEL_COLOR = 0xFF374151.toInt()

/**
 * Panel body shown inside the docked bottom panel. Panels are not modal: the
 * page preview above stays visible and updates live while a tool is open.
 */
@Composable
private fun EditorSheet(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        content()
    }
}

/**
 * Docked, non-modal tool panel rendered in the editor's bottom bar. It takes at
 * most ~42% of the screen height and scrolls internally, so the preview of the
 * page above always stays visible while adjusting sliders, colours or pages.
 */
@Composable
fun EditorPanelDock(content: @Composable () -> Unit) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.42f).dp
    Surface(
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
            content()
        }
    }
}

@Composable
private fun SheetHeader(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onDone: (() -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onDone != null) {
            TextButton(onClick = onDone) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Done")
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorSwatchRow(
    colors: List<Int>,
    selectedArgb: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        colors.forEach { argb ->
            val selected = argb == selectedArgb
            val transparent = ((argb ushr 24) and 0xFF) == 0
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .border(
                        width = if (selected) 2.dp else 0.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = CircleShape,
                    )
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(if (transparent) MaterialTheme.colorScheme.surfaceVariant else Color(argb))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable { onSelect(argb) },
                contentAlignment = Alignment.Center,
            ) {
                if (transparent) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Transparent",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                } else if (selected) {
                    val swatch = Color(argb)
                    val luminance = 0.299f * swatch.red + 0.587f * swatch.green + 0.114f * swatch.blue
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = if (luminance > 0.6f) Color.Black else Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    enabled: Boolean = true,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            valueRange = valueRange,
            enabled = enabled,
        )
    }
}

private fun signedPercent(value: Float): String {
    val percent = (value * 100).roundToInt()
    return if (percent > 0) "+$percent" else "$percent"
}

// ------------------------------------------------------------------- Add

@Composable
fun AddPanel(
    onDismiss: () -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onText: () -> Unit,
    onShape: () -> Unit,
    onQr: () -> Unit,
    onDraw: () -> Unit,
    onSticker: (String) -> Unit = {},
    onDocument: () -> Unit = {},
) {
    EditorSheet {
        SheetHeader(Icons.Rounded.Add, "Add to page", onDone = onDismiss)
        AddOption(Icons.Rounded.PhotoLibrary, "Photo from gallery", "Import JPG, PNG, WebP, HEIC…") {
            onDismiss()
            onGallery()
        }
        AddOption(Icons.Rounded.PhotoCamera, "Take photo", "Capture a document or passport photo") {
            onDismiss()
            onCamera()
        }
        AddOption(Icons.Rounded.TextFields, "Text", "Headings, paragraphs, labels") {
            onDismiss()
            onText()
        }
        AddOption(Icons.Rounded.Description, "PDF / document", "PDF pages merge karo, doc PC agent se convert hoga") {
            onDismiss()
            onDocument()
        }
        AddOption(Icons.Rounded.Category, "Shape", "Rectangle, ellipse or line") {
            onDismiss()
            onShape()
        }
        AddOption(Icons.Rounded.QrCode2, "QR code", "Create a scannable QR from any text or link") {
            onDismiss()
            onQr()
        }
        AddOption(Icons.Rounded.Draw, "Signature / drawing", "Draw with your finger on the page") {
            onDismiss()
            onDraw()
        }
        SectionLabel("Stickers")
        FlowRowChips {
            listOf("⭐", "❤️", "🔥", "👑", "🎉", "✨", "💡", "🎁", "🏆", "⚽", "🚗", "✈️", "🐾", "🌟", "💯", "✅").forEach { emoji ->
                FilterChip(
                    selected = false,
                    onClick = {
                        onSticker(emoji)
                        onDismiss()
                    },
                    label = { Text(emoji) },
                )
            }
        }
        Hint("Sticker page ke centre me add hoga — drag karke sahi jagah rakho, corner handle se size badlo.")
    }
}

@Composable
private fun AddOption(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Adjust

@Composable
fun AdjustPanel(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onEditText: (TextLayer) -> Unit,
    onDismiss: () -> Unit,
    onReplacePhoto: (ImageLayer) -> Unit = {},
) {
    val layer = ui.selectedLayer ?: return
    EditorSheet {
        when (layer) {
            is ImageLayer -> ImageAdjustSection(layer, viewModel, onDismiss)
            is TextLayer -> TextStyleSection(layer, viewModel, onEditText, onDismiss)
            is ShapeLayer -> ShapeStyleSection(layer, viewModel, onDismiss)
            is InkLayer -> InkStyleSection(layer, viewModel, onDismiss)
        }
        if (layer is ImageLayer && ui.templateSlots.isNotEmpty()) {
            TemplateSlotsSection(
                ui = ui,
                selectedImage = layer,
                viewModel = viewModel,
                onReplacePhoto = onReplacePhoto,
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        LayerCommonSection(layer, viewModel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateSlotsSection(
    ui: EditorUiState,
    selectedImage: ImageLayer,
    viewModel: EditorViewModel,
    onReplacePhoto: (ImageLayer) -> Unit,
) {
    val slots = ui.templateSlots
    val pageImages = ui.page?.layers.orEmpty().filterIsInstance<ImageLayer>()
    val selectedInSlot = selectedImage.occupiesAnySlot(slots)
    val linkedCount = pageImages.count { it.assetPath == selectedImage.assetPath && it.occupiesAnySlot(slots) }
    val filledCount = slots.count { slot -> pageImages.any { it.occupiesSlot(slot) } }
    SectionLabel("Template frames · $filledCount of ${slots.size} filled")
    Hint(
        if (selectedInSlot) {
            "This photo is fitted to a frame without stretching. Edits sync to all linked frames when auto-sync is on."
        } else {
            "Put this photo into a frame. It is center-cropped to the frame's exact size without stretching."
        },
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Auto-sync edits across linked frames", style = MaterialTheme.typography.bodyMedium)
            Hint(
                if (linkedCount > 1) "$linkedCount frames share this photo — edit once, all update."
                else "Import one photo on a template page to fill every frame automatically.",
            )
        }
        Switch(
            checked = ui.autoSyncTemplateSlots,
            onCheckedChange = viewModel::setAutoSyncTemplateSlots,
        )
    }
    if (slots.size <= 8) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            slots.forEach { slot ->
                val occupant = pageImages.lastOrNull { it.occupiesSlot(slot) }
                OutlinedButton(
                    onClick = {
                        if (occupant != null) {
                            viewModel.selectLayer(occupant.id)
                        } else {
                            viewModel.placeSelectedImageInSlot(slot.layerId)
                        }
                    },
                ) {
                    Text(if (occupant != null) "${slot.label} ✓" else slot.label, maxLines = 1)
                }
            }
        }
    }
    if (selectedInSlot) {
        OutlinedButton(
            onClick = { onReplacePhoto(selectedImage) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Use a different photo for this frame only")
        }
    }
    if (slots.size > 1) {
        OutlinedButton(
            onClick = viewModel::fillAllSlotsWithSelectedImage,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Use this photo for all ${slots.size} frames")
        }
    }
}

@Composable
private fun CurveEditorDialog(
    adj: ImageAdjustments,
    onDismiss: () -> Unit,
    onApply: (
        List<NormalizedPoint>,
        List<NormalizedPoint>,
        List<NormalizedPoint>,
        List<NormalizedPoint>,
    ) -> Unit,
) {
    var channel by remember { mutableStateOf(0) }
    var master by remember { mutableStateOf(adj.curveMaster) }
    var red by remember { mutableStateOf(adj.curveRed) }
    var green by remember { mutableStateOf(adj.curveGreen) }
    var blue by remember { mutableStateOf(adj.curveBlue) }
    fun currentPoints(): List<NormalizedPoint> = when (channel) {
        1 -> red
        2 -> green
        3 -> blue
        else -> master
    }
    fun setPoints(points: List<NormalizedPoint>) {
        when (channel) {
            1 -> red = points
            2 -> green = points
            3 -> blue = points
            else -> master = points
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tone curves") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Master", "Red", "Green", "Blue").forEachIndexed { index, label ->
                        FilterChip(
                            selected = channel == index,
                            onClick = { channel = index },
                            label = { Text(label) },
                        )
                    }
                }
                Text(
                    text = "Graph par tap karke naya point banao, point ko drag karke curve badlo. Upar = zyada brightness.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .pointerInput(channel) {
                            detectTapGestures { offset ->
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                if (w <= 0f || h <= 0f) return@detectTapGestures
                                val point = NormalizedPoint(
                                    x = (offset.x / w).coerceIn(0f, 1f),
                                    y = (1f - offset.y / h).coerceIn(0f, 1f),
                                )
                                val cur = currentPoints()
                                if (cur.none { kotlin.math.hypot(it.x - point.x, it.y - point.y) < 0.06f }) {
                                    setPoints((cur + point).sortedBy { it.x })
                                }
                            }
                        }
                        .pointerInput(channel) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                if (w <= 0f || h <= 0f) return@detectDragGestures
                                val point = NormalizedPoint(
                                    x = (change.position.x / w).coerceIn(0f, 1f),
                                    y = (1f - change.position.y / h).coerceIn(0f, 1f),
                                )
                                val cur = currentPoints()
                                var best = -1
                                var bestDist = Float.MAX_VALUE
                                cur.forEachIndexed { index, existing ->
                                    val dist = kotlin.math.hypot(existing.x - point.x, existing.y - point.y)
                                    if (dist < bestDist) {
                                        bestDist = dist
                                        best = index
                                    }
                                }
                                if (best >= 0 && bestDist < 0.18f) {
                                    val moved = if (best == 0 || best == cur.lastIndex) {
                                        NormalizedPoint(cur[best].x, point.y)
                                    } else {
                                        point
                                    }
                                    setPoints(
                                        cur.mapIndexed { index, existing ->
                                            if (index == best) moved else existing
                                        }.sortedBy { it.x },
                                    )
                                }
                            }
                        },
                ) {
                    val w = size.width
                    val h = size.height
                    drawRect(Color(0xFF111827))
                    for (i in 1..3) {
                        drawLine(Color(0xFF374151), Offset(w * i / 4f, 0f), Offset(w * i / 4f, h), 1f)
                        drawLine(Color(0xFF374151), Offset(0f, h * i / 4f), Offset(w, h * i / 4f), 1f)
                    }
                    drawLine(Color(0xFF6B7280), Offset(0f, h), Offset(w, 0f), 1.5f)
                    fun drawCurve(points: List<NormalizedPoint>, color: Color) {
                        val path = Path()
                        points.sortedBy { it.x }.forEachIndexed { index, p ->
                            val px = p.x * w
                            val py = (1f - p.y) * h
                            if (index == 0) path.moveTo(px, py) else path.lineTo(px, py)
                        }
                        drawPath(path, color, style = Stroke(width = 3f))
                    }
                    drawCurve(master, Color.White)
                    drawCurve(red, Color(0xFFF87171))
                    drawCurve(green, Color(0xFF4ADE80))
                    drawCurve(blue, Color(0xFF60A5FA))
                    currentPoints().forEach { p ->
                        val center = Offset(p.x * w, (1f - p.y) * h)
                        drawCircle(Color.White, radius = 9f, center = center)
                        drawCircle(Color(0xFF111827), radius = 9f, center = center, style = Stroke(width = 2f))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { setPoints(CurvePoints.IDENTITY) }) {
                        Text("Reset this curve")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(master, red, green, blue) }) { Text("Apply curves") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ImageAdjustSection(
    layer: ImageLayer,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    SheetHeader(Icons.Rounded.Image, "Adjust image", layer.name, onDone = onDismiss)
    val adj = layer.adjustments
    SectionLabel("Filter presets")
    FlowRowChips {
        listOf("Original", "Vivid", "Warm", "Cool", "Mono", "Sepia", "Vintage", "Fade").forEach { name ->
            FilterChip(
                selected = false,
                onClick = {
                    val preset = when (name) {
                        "Vivid" -> com.docstudio.core.model.ImageAdjustments(saturation = 0.45f, vibrance = 0.5f, contrast = 0.15f)
                        "Warm" -> com.docstudio.core.model.ImageAdjustments(warmth = 0.5f, saturation = 0.15f)
                        "Cool" -> com.docstudio.core.model.ImageAdjustments(warmth = -0.45f, tint = -0.12f, saturation = 0.05f)
                        "Mono" -> com.docstudio.core.model.ImageAdjustments(grayscale = true, contrast = 0.12f)
                        "Sepia" -> com.docstudio.core.model.ImageAdjustments(warmth = 0.55f, saturation = -0.35f, contrast = 0.08f, fade = 0.14f)
                        "Vintage" -> com.docstudio.core.model.ImageAdjustments(fade = 0.45f, saturation = -0.3f, warmth = 0.3f, contrast = -0.1f)
                        "Fade" -> com.docstudio.core.model.ImageAdjustments(fade = 0.6f, contrast = -0.15f, saturation = -0.12f)
                        else -> com.docstudio.core.model.ImageAdjustments()
                    }
                    viewModel.updateAdjustments { preset }
                    viewModel.commitEdit()
                },
                label = { Text(name) },
            )
        }
    }
    LabeledSlider("Brightness", adj.brightness, -1f..1f, signedPercent(adj.brightness),
        { v -> viewModel.updateAdjustments { it.copy(brightness = v) } }, viewModel::commitEdit)
    LabeledSlider("Contrast", adj.contrast, -1f..1f, signedPercent(adj.contrast),
        { v -> viewModel.updateAdjustments { it.copy(contrast = v) } }, viewModel::commitEdit)
    LabeledSlider("Saturation", adj.saturation, -1f..1f, signedPercent(adj.saturation),
        { v -> viewModel.updateAdjustments { it.copy(saturation = v) } }, viewModel::commitEdit)
    LabeledSlider("Exposure", adj.exposure, -1f..1f, signedPercent(adj.exposure),
        { v -> viewModel.updateAdjustments { it.copy(exposure = v) } }, viewModel::commitEdit)
    LabeledSlider("Warmth", adj.warmth, -1f..1f, signedPercent(adj.warmth),
        { v -> viewModel.updateAdjustments { it.copy(warmth = v) } }, viewModel::commitEdit)
    LabeledSlider("Tint (green ↔ magenta)", adj.tint, -1f..1f, signedPercent(adj.tint),
        { v -> viewModel.updateAdjustments { it.copy(tint = v) } }, viewModel::commitEdit)
    LabeledSlider("Fade", adj.fade, -1f..1f, signedPercent(adj.fade),
        { v -> viewModel.updateAdjustments { it.copy(fade = v) } }, viewModel::commitEdit)
    LabeledSlider("Vibrance", adj.vibrance, -1f..1f, signedPercent(adj.vibrance),
        { v -> viewModel.updateAdjustments { it.copy(vibrance = v) } }, viewModel::commitEdit)
    SectionLabel("Levels")
    LabeledSlider("Input black", adj.levelsInMin, 0f..0.45f, "${(adj.levelsInMin * 100).roundToInt()}%",
        { v -> viewModel.updateAdjustments { it.copy(levelsInMin = v.coerceAtMost(it.levelsInMax - 0.05f)) } }, viewModel::commitEdit)
    LabeledSlider("Input white", adj.levelsInMax, 0.55f..1f, "${(adj.levelsInMax * 100).roundToInt()}%",
        { v -> viewModel.updateAdjustments { it.copy(levelsInMax = v.coerceAtLeast(it.levelsInMin + 0.05f)) } }, viewModel::commitEdit)
    LabeledSlider("Gamma (midtones)", adj.levelsGamma, 0.2f..3f, String.format(java.util.Locale.US, "%.2f", adj.levelsGamma),
        { v -> viewModel.updateAdjustments { it.copy(levelsGamma = v) } }, viewModel::commitEdit)
    LabeledSlider("Output black", adj.levelsOutMin, 0f..0.45f, "${(adj.levelsOutMin * 100).roundToInt()}%",
        { v -> viewModel.updateAdjustments { it.copy(levelsOutMin = v.coerceAtMost(it.levelsOutMax)) } }, viewModel::commitEdit)
    LabeledSlider("Output white", adj.levelsOutMax, 0.55f..1f, "${(adj.levelsOutMax * 100).roundToInt()}%",
        { v -> viewModel.updateAdjustments { it.copy(levelsOutMax = v.coerceAtLeast(it.levelsOutMin)) } }, viewModel::commitEdit)
    var showCurve by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { showCurve = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Tone curves (RGB)")
    }
    if (showCurve) {
        CurveEditorDialog(
            adj = adj,
            onDismiss = { showCurve = false },
            onApply = { m, r, g, b ->
                viewModel.updateAdjustments {
                    it.copy(curveMaster = m, curveRed = r, curveGreen = g, curveBlue = b)
                }
                viewModel.commitEdit()
                showCurve = false
            },
        )
    }
    SectionLabel("Area selection")
    Hint("Saare adjustments sirf chune hue hisse par lagenge. Feather kinare ko soft karta hai, Invert (reverse) bahar ka hissa select karta hai.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = layer.selection == null,
            onClick = { viewModel.setImageSelection(null) },
            label = { Text("None") },
        )
        FilterChip(
            selected = layer.selection?.ellipse == false,
            onClick = {
                viewModel.setImageSelection(layer.selection?.copy(ellipse = false) ?: ImageSelection())
            },
            label = { Text("Rectangle") },
        )
        FilterChip(
            selected = layer.selection?.ellipse == true,
            onClick = {
                viewModel.setImageSelection(layer.selection?.copy(ellipse = true) ?: ImageSelection(ellipse = true))
            },
            label = { Text("Ellipse") },
        )
    }
    layer.selection?.let { sel ->
        LabeledSlider("Left", sel.left, 0f..0.95f, "${(sel.left * 100).roundToInt()}%",
            { v -> viewModel.updateImageSelection { it.copy(left = v.coerceAtMost(it.right - 0.02f)) } }, viewModel::commitEdit)
        LabeledSlider("Top", sel.top, 0f..0.95f, "${(sel.top * 100).roundToInt()}%",
            { v -> viewModel.updateImageSelection { it.copy(top = v.coerceAtMost(it.bottom - 0.02f)) } }, viewModel::commitEdit)
        LabeledSlider("Right", sel.right, 0.05f..1f, "${(sel.right * 100).roundToInt()}%",
            { v -> viewModel.updateImageSelection { it.copy(right = v.coerceAtLeast(it.left + 0.02f)) } }, viewModel::commitEdit)
        LabeledSlider("Bottom", sel.bottom, 0.05f..1f, "${(sel.bottom * 100).roundToInt()}%",
            { v -> viewModel.updateImageSelection { it.copy(bottom = v.coerceAtLeast(it.top + 0.02f)) } }, viewModel::commitEdit)
        LabeledSlider("Feather (soft edge)", sel.feather, 0f..0.5f, String.format(java.util.Locale.US, "%.2f", sel.feather),
            { v -> viewModel.updateImageSelection { it.copy(feather = v) } }, viewModel::commitEdit)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = sel.invert,
                onClick = {
                    viewModel.updateImageSelection { it.copy(invert = !sel.invert) }
                    viewModel.commitEdit()
                },
                label = { Text("Invert selection (reverse)") },
            )
        }
    }
    SectionLabel("Free transform")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = viewModel::enterPerspectiveMode, modifier = Modifier.weight(1f)) {
            Text("Free transform")
        }
        OutlinedButton(onClick = viewModel::enterCropMode, modifier = Modifier.weight(1f)) {
            Text("Crop")
        }
    }
    Hint("Free transform: photo ke chaaro corner kheecho — ratio distort aur perspective correction milega.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Black & white", style = MaterialTheme.typography.bodyMedium)
            Hint("Remove all colour from the photo")
        }
        Switch(
            checked = adj.grayscale,
            onCheckedChange = { checked ->
                viewModel.updateAdjustments { it.copy(grayscale = checked) }
                viewModel.commitEdit()
            },
        )
    }
    OutlinedButton(
        onClick = viewModel::resetAdjustments,
        enabled = !adj.isDefault,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Reset adjustments")
    }
    Hint("All adjustments are non-destructive. The original photo is never changed.")
}

@Composable
private fun TextStyleSection(
    layer: TextLayer,
    viewModel: EditorViewModel,
    onEditText: (TextLayer) -> Unit,
    onDismiss: () -> Unit,
) {
    SheetHeader(Icons.Rounded.TextFields, "Text style", layer.name, onDone = onDismiss)
    OutlinedButton(onClick = { onEditText(layer) }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Edit text, size & alignment")
    }
    LabeledSlider(
        label = "Font size",
        value = layer.fontSizePt,
        valueRange = 6f..96f,
        valueText = "${layer.fontSizePt.roundToInt()} pt",
        onChange = { v -> viewModel.updateSelectedText { it.copy(fontSizePt = v) } },
        onFinished = viewModel::commitEdit,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = layer.bold,
            onClick = { viewModel.updateSelectedText { it.copy(bold = !layer.bold) }; viewModel.commitEdit() },
            label = { Text("Bold") },
        )
        FilterChip(
            selected = layer.italic,
            onClick = { viewModel.updateSelectedText { it.copy(italic = !layer.italic) }; viewModel.commitEdit() },
            label = { Text("Italic") },
        )
    }
    SectionLabel("Font")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FontFamily.entries.forEach { family ->
            FilterChip(
                selected = layer.fontFamily == family,
                onClick = { viewModel.updateSelectedText { it.copy(fontFamily = family) }; viewModel.commitEdit() },
                label = { Text(family.label) },
            )
        }
    }
    SectionLabel("Alignment")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextAlignment.entries.forEach { alignment ->
            FilterChip(
                selected = layer.alignment == alignment,
                onClick = {
                    viewModel.updateSelectedText { it.copy(alignment = alignment) }
                    viewModel.commitEdit()
                },
                label = {
                    Text(
                        when (alignment) {
                            TextAlignment.START -> "Left"
                            TextAlignment.CENTER -> "Center"
                            TextAlignment.END -> "Right"
                        },
                    )
                },
            )
        }
    }
    SectionLabel("Text colour")
    ColorSwatchRow(
        colors = ObjectColors,
        selectedArgb = layer.colorArgb,
        onSelect = viewModel::setSelectedTextColor,
    )
    SectionLabel("Decoration")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = layer.underline,
            onClick = { viewModel.updateSelectedText { it.copy(underline = !layer.underline) }; viewModel.commitEdit() },
            label = { Text("Underline") },
        )
        FilterChip(
            selected = layer.strikeThrough,
            onClick = { viewModel.updateSelectedText { it.copy(strikeThrough = !layer.strikeThrough) }; viewModel.commitEdit() },
            label = { Text("Strike") },
        )
        FilterChip(
            selected = layer.shadowEnabled,
            onClick = { viewModel.updateSelectedText { it.copy(shadowEnabled = !layer.shadowEnabled) }; viewModel.commitEdit() },
            label = { Text("Shadow") },
        )
    }
    LabeledSlider(
        label = "Letter spacing",
        value = layer.letterSpacing,
        valueRange = -0.05f..0.4f,
        valueText = String.format(java.util.Locale.US, "%.2f em", layer.letterSpacing),
        onChange = { v -> viewModel.updateSelectedText { it.copy(letterSpacing = v) } },
        onFinished = viewModel::commitEdit,
    )
    LabeledSlider(
        label = "Line spacing",
        value = layer.lineSpacing,
        valueRange = 0.85f..2f,
        valueText = String.format(java.util.Locale.US, "%.2f", layer.lineSpacing),
        onChange = { v -> viewModel.updateSelectedText { it.copy(lineSpacing = v) } },
        onFinished = viewModel::commitEdit,
    )
    LabeledSlider(
        label = "Outline width",
        value = layer.outlineWidthMm.toFloat(),
        valueRange = 0f..2f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.outlineWidthMm),
        onChange = { v -> viewModel.updateSelectedText { it.copy(outlineWidthMm = v.toDouble()) } },
        onFinished = viewModel::commitEdit,
    )
    SectionLabel("Outline colour")
    ColorSwatchRow(
        colors = ObjectColors,
        selectedArgb = layer.outlineColorArgb,
        onSelect = { c ->
            viewModel.updateSelectedText { it.copy(outlineColorArgb = c) }
            viewModel.commitEdit()
        },
    )
    LabeledSlider(
        label = "Shadow blur",
        value = layer.shadowBlurMm.toFloat(),
        valueRange = 0f..3f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.shadowBlurMm),
        onChange = { v -> viewModel.updateSelectedText { it.copy(shadowBlurMm = v.toDouble()) } },
        onFinished = viewModel::commitEdit,
    )
    LabeledSlider(
        label = "Shadow offset",
        value = layer.shadowOffsetMm.toFloat(),
        valueRange = 0f..2f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.shadowOffsetMm),
        onChange = { v -> viewModel.updateSelectedText { it.copy(shadowOffsetMm = v.toDouble()) } },
        onFinished = viewModel::commitEdit,
    )
    SectionLabel("Highlight (background)")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = layer.backgroundColorArgb == null,
            onClick = {
                viewModel.updateSelectedText { it.copy(backgroundColorArgb = null) }
                viewModel.commitEdit()
            },
            label = { Text("None") },
        )
    }
    ColorSwatchRow(
        colors = ObjectColors,
        selectedArgb = layer.backgroundColorArgb ?: layer.colorArgb,
        onSelect = { c ->
            viewModel.updateSelectedText { it.copy(backgroundColorArgb = c) }
            viewModel.commitEdit()
        },
    )
    LabeledSlider(
        label = "Highlight padding",
        value = layer.backgroundPaddingMm.toFloat(),
        valueRange = 0f..4f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.backgroundPaddingMm),
        onChange = { v -> viewModel.updateSelectedText { it.copy(backgroundPaddingMm = v.toDouble()) } },
        onFinished = viewModel::commitEdit,
    )
}

@Composable
private fun ShapeStyleSection(
    layer: ShapeLayer,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    SheetHeader(
        icon = Icons.Rounded.Category,
        title = layer.name,
        subtitle = when (layer.shape) {
            com.docstudio.core.model.ShapeKind.RECTANGLE -> "Rectangle"
            com.docstudio.core.model.ShapeKind.ELLIPSE -> "Ellipse"
            com.docstudio.core.model.ShapeKind.LINE -> "Line"
            com.docstudio.core.model.ShapeKind.TRIANGLE -> "Triangle"
            com.docstudio.core.model.ShapeKind.STAR -> "Star"
            com.docstudio.core.model.ShapeKind.ROUNDED_RECTANGLE -> "Rounded rectangle"
        },
        onDone = onDismiss,
    )
    SectionLabel("Shape")
    FlowRowChips {
        com.docstudio.core.model.ShapeKind.entries.forEach { kind ->
            FilterChip(
                selected = layer.shape == kind,
                onClick = { viewModel.setSelectedShapeKind(kind) },
                label = {
                    Text(
                        when (kind) {
                            com.docstudio.core.model.ShapeKind.RECTANGLE -> "Rectangle"
                            com.docstudio.core.model.ShapeKind.ELLIPSE -> "Ellipse"
                            com.docstudio.core.model.ShapeKind.LINE -> "Line"
                            com.docstudio.core.model.ShapeKind.TRIANGLE -> "Triangle"
                            com.docstudio.core.model.ShapeKind.STAR -> "Star"
                            com.docstudio.core.model.ShapeKind.ROUNDED_RECTANGLE -> "Rounded"
                        },
                    )
                },
            )
        }
    }
    SectionLabel("Colour")
    val current = layer.fillColorArgb ?: layer.strokeColorArgb ?: LABEL_COLOR
    ColorSwatchRow(
        colors = ObjectColors,
        selectedArgb = current,
        onSelect = viewModel::setSelectedShapeColor,
    )
    if (layer.shape == com.docstudio.core.model.ShapeKind.RECTANGLE ||
        layer.shape == com.docstudio.core.model.ShapeKind.ROUNDED_RECTANGLE
    ) {
        LabeledSlider(
            label = "Corner radius",
            value = layer.cornerRadiusMm.toFloat(),
            valueRange = 0f..20f,
            valueText = String.format(java.util.Locale.US, "%.1f mm", layer.cornerRadiusMm),
            onChange = { v -> viewModel.updateSelectedShapeCornerRadius(v.toDouble()) },
            onFinished = viewModel::commitEdit,
        )
    }
    if (layer.shape != com.docstudio.core.model.ShapeKind.LINE) {
        SectionLabel("Outline colour")
        ColorSwatchRow(
            colors = ObjectColors,
            selectedArgb = layer.strokeColorArgb ?: current,
            onSelect = viewModel::setSelectedShapeStrokeColor,
        )
    }
    LabeledSlider(
        label = "Outline width",
        value = layer.strokeWidthMm.toFloat(),
        valueRange = 0f..8f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.strokeWidthMm),
        onChange = { v -> viewModel.updateSelectedShapeStrokeWidth(v.toDouble()) },
        onFinished = viewModel::commitEdit,
    )
}

@Composable
private fun InkStyleSection(
    layer: InkLayer,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    SheetHeader(Icons.Rounded.Draw, "Drawing style", layer.name, onDone = onDismiss)
    SectionLabel("Stroke colour")
    ColorSwatchRow(
        colors = ObjectColors,
        selectedArgb = layer.colorArgb,
        onSelect = viewModel::setSelectedInkColor,
    )
    LabeledSlider(
        label = "Stroke width",
        value = layer.strokeWidthMm.toFloat(),
        valueRange = 0.2f..4f,
        valueText = String.format(java.util.Locale.US, "%.1f mm", layer.strokeWidthMm),
        onChange = { v -> viewModel.updateSelectedInkWidth(v.toDouble()) },
        onFinished = viewModel::commitEdit,
    )
}

@Composable
private fun LayerCommonSection(layer: Layer, viewModel: EditorViewModel) {
    SectionLabel("Layer")
    LabeledSlider(
        label = "Opacity",
        value = layer.opacity,
        valueRange = 0f..1f,
        valueText = "${(layer.opacity * 100).roundToInt()}%",
        onChange = viewModel::updateSelectedOpacity,
        onFinished = viewModel::commitEdit,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = viewModel::duplicateSelectedLayer,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Duplicate")
        }
        OutlinedButton(
            onClick = viewModel::deleteSelectedLayer,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Delete")
        }
    }
}

// ---------------------------------------------------------------- Rotate

@Composable
fun RotatePanel(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    val layer = ui.selectedLayer as? ImageLayer ?: return
    EditorSheet {
        SheetHeader(Icons.Rounded.RotateRight, "Rotate image", layer.name, onDone = onDismiss)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { viewModel.rotateSelectedSource(clockwise = false) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 16.dp),
            ) {
                Icon(Icons.Rounded.RotateLeft, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Left 90°")
            }
            OutlinedButton(
                onClick = { viewModel.rotateSelectedSource(clockwise = true) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 16.dp),
            ) {
                Icon(Icons.Rounded.RotateRight, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Right 90°")
            }
        }
        Hint(
            "Current orientation: ${((layer.sourceRotationDeg % 360) + 360) % 360}°. " +
                "Rotation is non-destructive and keeps crops and perspective corrections aligned.",
        )
    }
}

// ------------------------------------------------------------ Background

@Composable
fun BackgroundPanel(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    val layer = ui.selectedLayer as? ImageLayer ?: return
    EditorSheet {
        SheetHeader(Icons.Rounded.Image, "Photo background", layer.name, onDone = onDismiss)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Remove plain background", style = MaterialTheme.typography.bodyMedium)
                Hint("Replaces the plain border colour (wall, paper, studio backdrop) with the colour you pick.")
            }
            Switch(
                checked = layer.removeBackground,
                onCheckedChange = viewModel::setRemoveBackground,
            )
        }
        SectionLabel("New background colour")
        ColorSwatchRow(
            colors = BackgroundColors,
            selectedArgb = layer.backgroundColorArgb,
            onSelect = viewModel::setBackgroundColor,
        )
        LabeledSlider(
            label = "Colour tolerance",
            value = layer.backgroundTolerance,
            valueRange = 0.01f..0.45f,
            valueText = "${(layer.backgroundTolerance * 100).roundToInt()}%",
            onChange = viewModel::setBackgroundTolerance,
            onFinished = viewModel::commitEdit,
            enabled = layer.removeBackground,
        )
        Hint(
            "Higher tolerance removes more shades close to the border colour. " +
                "Transparent keeps the page background visible through removed areas.",
        )
    }
}

// ---------------------------------------------------------------- Layers

@Composable
fun LayersPanel(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    val page = ui.page ?: return
    EditorSheet {
        SheetHeader(Icons.Rounded.Layers, "Layers", "${page.layers.size} on this page", onDone = onDismiss)
        if (page.layers.isEmpty()) {
            Hint("This page is empty. Use Add to import a photo or insert text, shapes and QR codes.")
        } else {
            val topFirst = page.layers.asReversed()
            topFirst.forEachIndexed { reversedIndex, layer ->
                val index = page.layers.lastIndex - reversedIndex
                val selected = layer.id == ui.selectedLayerId
                Surface(
                    onClick = { viewModel.selectLayer(layer.id) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = layerIcon(layer),
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = layer.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = layerTypeLabel(layer),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { viewModel.toggleLayerVisibility(layer.id) }) {
                                Icon(
                                    imageVector = if (layer.visible) Icons.Rounded.Visibility
                                    else Icons.Rounded.VisibilityOff,
                                    contentDescription = if (layer.visible) "Hide layer" else "Show layer",
                                )
                            }
                        }
                        if (selected) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { viewModel.bringLayerForward(layer.id) },
                                    enabled = index < page.layers.lastIndex,
                                ) {
                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "Bring forward")
                                }
                                IconButton(
                                    onClick = { viewModel.sendLayerBackward(layer.id) },
                                    enabled = index > 0,
                                ) {
                                    Icon(Icons.Rounded.ArrowDownward, contentDescription = "Send backward")
                                }
                                IconButton(onClick = viewModel::duplicateSelectedLayer) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate layer")
                                }
                                IconButton(onClick = { viewModel.deleteLayer(layer.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete layer")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

fun layerIcon(layer: Layer): ImageVector = when (layer) {
    is ImageLayer -> Icons.Rounded.Image
    is TextLayer -> Icons.Rounded.TextFields
    is ShapeLayer -> Icons.Rounded.Category
    is InkLayer -> Icons.Rounded.Draw
}

fun layerTypeLabel(layer: Layer): String = when (layer) {
    is ImageLayer -> "Image"
    is TextLayer -> "Text"
    is ShapeLayer -> "Shape"
    is InkLayer -> "Drawing"
}

// ------------------------------------------------------------ Page setup

/** Units offered for the custom page size fields; page sizes are stored in mm. */
private enum class PageSizeUnit(val label: String, val factorToMm: Double) {
    MM("mm", 1.0),
    CM("cm", 10.0),
    INCH("inch", 25.4),
    ;

    fun toMm(value: Double): Double = value * factorToMm
    fun fromMm(valueMm: Double): Double = valueMm / factorToMm
}

private fun formatUnitValue(value: Double): String =
    String.format(java.util.Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

@Composable
fun PageSetupPanel(
    ui: EditorUiState,
    viewModel: EditorViewModel,
    onDismiss: () -> Unit,
) {
    val page = ui.page ?: return
    var sizeUnit by remember(page.id) { mutableStateOf(PageSizeUnit.MM) }
    var customWidth by remember(page.id, page.size.widthMm, sizeUnit) {
        mutableStateOf(formatUnitValue(sizeUnit.fromMm(page.size.widthMm)))
    }
    var customHeight by remember(page.id, page.size.heightMm, sizeUnit) {
        mutableStateOf(formatUnitValue(sizeUnit.fromMm(page.size.heightMm)))
    }
    val parsedWidth = customWidth.trim().replace(',', '.').toDoubleOrNull()
    val parsedHeight = customHeight.trim().replace(',', '.').toDoubleOrNull()
    val widthMm = parsedWidth?.let { sizeUnit.toMm(it) }
    val heightMm = parsedHeight?.let { sizeUnit.toMm(it) }
    val customValid = widthMm != null && heightMm != null &&
        widthMm in 20.0..2000.0 && heightMm in 20.0..2000.0
    EditorSheet {
        SheetHeader(
            icon = Icons.Rounded.Description,
            title = "Pages & paper",
            subtitle = "Page ${ui.pageIndex + 1} of ${ui.pageCount}",
            onDone = onDismiss,
        )
        SectionLabel("Pages")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(ui.pageCount) { index ->
                FilterChip(
                    selected = index == ui.pageIndex,
                    onClick = { viewModel.selectPage(index) },
                    label = { Text("Page ${index + 1}") },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = viewModel::addPage) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add page")
            }
            OutlinedButton(onClick = viewModel::duplicatePage) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Duplicate")
            }
            OutlinedButton(
                onClick = { viewModel.moveCurrentPage(-1) },
                enabled = ui.pageIndex > 0,
            ) {
                Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Move earlier")
            }
            OutlinedButton(
                onClick = { viewModel.moveCurrentPage(1) },
                enabled = ui.pageIndex < ui.pageCount - 1,
            ) {
                Icon(Icons.Rounded.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Move later")
            }
            OutlinedButton(
                onClick = { viewModel.deletePage() },
                enabled = ui.pageCount > 1,
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Delete page")
            }
        }
        Hint("Page order here is the print and PDF export order. New pages are added after the current page.")
        SectionLabel("Paper size (this page)")
        FlowRowChips {
            PaperPreset.entries.forEach { preset ->
                val selected = page.size.matchesPreset(preset.pageSize)
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.applyPaperPreset(preset) },
                    label = { Text(paperPresetLabel(preset)) },
                )
            }
        }
        SectionLabel("Custom size")
        FlowRowChips {
            PageSizeUnit.entries.forEach { unit ->
                FilterChip(
                    selected = sizeUnit == unit,
                    onClick = { sizeUnit = unit },
                    label = { Text(unit.label) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = customWidth,
                onValueChange = { value ->
                    if (value.length <= 7 && value.all { it.isDigit() || it == '.' || it == ',' }) {
                        customWidth = value
                    }
                },
                label = { Text("Width") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = customHeight,
                onValueChange = { value ->
                    if (value.length <= 7 && value.all { it.isDigit() || it == '.' || it == ',' }) {
                        customHeight = value
                    }
                },
                label = { Text("Height") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    if (widthMm != null && heightMm != null) {
                        viewModel.setCustomPageSize(widthMm, heightMm)
                    }
                },
                enabled = customValid,
            ) {
                Text("Apply")
            }
        }
        Hint("Unit chuno (mm/cm/inch) — size 20 se 2000 mm tak, e.g. 50 × 70 mm ya 8.27 × 11.69 inch (A4). Export, share aur print isi exact page size par hoga.")
        SectionLabel("Orientation")
        FlowRowChips {
            FilterChip(
                selected = !page.size.isLandscape,
                onClick = { viewModel.setPageLandscape(false) },
                label = { Text("Portrait") },
            )
            FilterChip(
                selected = page.size.isLandscape,
                onClick = { viewModel.setPageLandscape(true) },
                label = { Text("Landscape") },
            )
        }
        if (ui.pageCount > 1) {
            OutlinedButton(
                onClick = viewModel::applyCurrentPageSizeToAll,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Apply this paper size to all ${ui.pageCount} pages")
            }
        }
        Hint(
            "Page size: ${String.format(java.util.Locale.US, "%.1f", page.size.widthMm)} × " +
                "${String.format(java.util.Locale.US, "%.1f", page.size.heightMm)} mm · " +
                "${(page.size.widthMm / 25.4 * 300).toInt()} × ${(page.size.heightMm / 25.4 * 300).toInt()} px @300 DPI"
        )
        if (ui.templateSlots.isNotEmpty()) {
            OutlinedButton(
                onClick = viewModel::removeTemplateGuides,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Remove template guide lines")
            }
        }
        SectionLabel("Page background")
        ColorSwatchRow(
            colors = BackgroundColors,
            selectedArgb = page.backgroundColorArgb,
            onSelect = viewModel::setPageBackground,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowChips(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        content()
    }
}

private fun paperPresetLabel(preset: PaperPreset): String = when (preset) {
    PaperPreset.A3 -> "A3"
    PaperPreset.A4 -> "A4"
    PaperPreset.A5 -> "A5"
    PaperPreset.LETTER -> "Letter"
    PaperPreset.LEGAL -> "Legal"
}

private fun PageSize.matchesPreset(preset: PageSize): Boolean {
    val a = portrait()
    val b = preset.portrait()
    return kotlin.math.abs(a.widthMm - b.widthMm) < 0.6 && kotlin.math.abs(a.heightMm - b.heightMm) < 0.6
}
