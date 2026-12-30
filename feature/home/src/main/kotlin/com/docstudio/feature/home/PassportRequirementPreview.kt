package com.docstudio.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docstudio.core.templates.PassportStandard
import java.util.Locale

/**
 * Searchable country picker + diagram-style official-requirement preview.
 * The guide is rendered from the catalog numbers (not a bitmap screenshot) so
 * it stays sharp on every screen and never needs a network connection.
 */
@Composable
internal fun PassportStandardPicker(
    selected: PassportStandard,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (PassportStandard) -> Unit,
) {
    val results = com.docstudio.core.templates.PassportStandardCatalog.search(query)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text("Search country or ISO code (all countries)") },
        placeholder = { Text("e.g. India, US, Nigeria, Germany") },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = if (query.isBlank()) {
            "${com.docstudio.core.templates.PassportStandardCatalog.all.size} countries & territories — scroll or search"
        } else {
            "${results.size} match(es) for \"${query.trim()}\""
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp),
    ) {
        if (results.isEmpty()) {
            Text(
                text = "No country matched. Try the English country name or 2-letter code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp),
            ) {
                items(items = results, key = { it.id }) { option ->
                    val isSelected = option.id == selected.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(option) }
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent,
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${option.countryName} · ${option.countryCode}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${option.documentLabel} · ${formatDim(option.widthMm)} × ${formatDim(option.heightMm)} mm",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PassportRequirementPreview(
    standard: PassportStandard,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    OutlinedCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Official-requirement preview",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = standard.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RequirementDiagram(
                    standard = standard,
                    modifier = Modifier
                        .width(148.dp)
                        .aspectRatio(standard.aspectRatio, matchHeightConstraintsFirst = false),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PreviewFact("Photo size", "${formatDim(standard.widthMm)} × ${formatDim(standard.heightMm)} mm")
                    PreviewFact(
                        "In inches",
                        String.format(
                            Locale.US,
                            "%.2f × %.2f in",
                            standard.widthInch,
                            standard.heightInch,
                        ),
                    )
                    PreviewFact("Head", "${formatDim(standard.headMinMm)}–${formatDim(standard.headMaxMm)} mm")
                    PreviewFact("Background", standard.backgroundNote)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(standard.backgroundArgb))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Background swatch · ${standard.headNote}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = standard.officialNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Official source",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = standard.officialSourceName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                TextButton(
                    onClick = {
                        runCatching { uriHandler.openUri(standard.officialSourceUrl) }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Open source")
                }
            }
            Text(
                text = "Diagram is a visual guide based on published requirements, not a government screenshot. " +
                    "Rules change — confirm the latest rule with the concerned authority before printing.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PreviewFact(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * Scaled "screenshot-like" requirement diagram: passport photo box with a
 * neutral head-and-shoulders silhouette, head-height band and dimension lines.
 */
@Composable
private fun RequirementDiagram(
    standard: PassportStandard,
    modifier: Modifier = Modifier,
) {
    val bg = Color(standard.backgroundArgb)
    val ink = Color(0xFF334155)
    val headFill = Color(0xFF94A3B8)
    val headStroke = Color(0xFF475569)
    val guide = Color(0xFF2563EB)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // Paper / photo background.
            drawRect(color = bg, size = size)
            val pad = 6.dp.toPx()
            val frame = Size(w - pad * 2f, h - pad * 2f)
            val left = pad
            val top = pad
            drawRect(
                color = Color(0xFF0F172A),
                topLeft = Offset(left, top),
                size = frame,
                style = Stroke(width = 1.5.dp.toPx()),
            )
            val chinY = top + frame.height * 0.90f
            val crownMinY = chinY - frame.height * standard.headMaxFraction
            val crownMaxY = chinY - frame.height * standard.headMinFraction
            val headHeight = (chinY - crownMinY).coerceAtLeast(frame.height * 0.25f)
            val headWidth = headHeight * 0.72f
            val headCx = left + frame.width * 0.5f
            clipRect(left, top, left + frame.width, top + frame.height) {
                // Shoulders.
                drawOval(
                    color = headFill.copy(alpha = 0.85f),
                    topLeft = Offset(headCx - frame.width * 0.42f, chinY + frame.height * 0.01f),
                    size = Size(frame.width * 0.84f, frame.height * 0.44f),
                )
                // Neck.
                drawRect(
                    color = headFill.copy(alpha = 0.95f),
                    topLeft = Offset(headCx - headWidth * 0.28f, chinY - headHeight * 0.20f),
                    size = Size(headWidth * 0.56f, headHeight * 0.30f),
                )
                // Head.
                drawOval(
                    color = headFill,
                    topLeft = Offset(headCx - headWidth / 2f, crownMinY),
                    size = Size(headWidth, headHeight),
                )
                // Hair/crown cap hint.
                drawArc(
                    color = headStroke.copy(alpha = 0.55f),
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(headCx - headWidth / 2f, crownMinY),
                    size = Size(headWidth, headHeight * 0.55f),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            // Head-height range band (crown between min and max).
            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
            drawLine(
                color = guide,
                start = Offset(left, crownMinY),
                end = Offset(left + frame.width, crownMinY),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = dash,
            )
            if (crownMaxY > crownMinY + 1f) {
                drawLine(
                    color = guide,
                    start = Offset(left, crownMaxY),
                    end = Offset(left + frame.width, crownMaxY),
                    strokeWidth = 1.2.dp.toPx(),
                    pathEffect = dash,
                )
            }
            // Chin line.
            drawLine(
                color = guide.copy(alpha = 0.65f),
                start = Offset(left, chinY),
                end = Offset(left + frame.width, chinY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dash,
            )
            // Width dimension arrow under the frame.
            val arrowY = top + frame.height - 5.dp.toPx()
            drawLine(
                color = ink,
                start = Offset(left + 4.dp.toPx(), arrowY),
                end = Offset(left + frame.width - 4.dp.toPx(), arrowY),
                strokeWidth = 1.2.dp.toPx(),
            )
            drawLine(
                color = ink,
                start = Offset(left + 4.dp.toPx(), arrowY - 4.dp.toPx()),
                end = Offset(left + 4.dp.toPx(), arrowY + 4.dp.toPx()),
                strokeWidth = 1.2.dp.toPx(),
            )
            drawLine(
                color = ink,
                start = Offset(left + frame.width - 4.dp.toPx(), arrowY - 4.dp.toPx()),
                end = Offset(left + frame.width - 4.dp.toPx(), arrowY + 4.dp.toPx()),
                strokeWidth = 1.2.dp.toPx(),
            )
            // Rounded corner marker for ID-photo feel.
            drawRoundRect(
                color = Color.Transparent,
                topLeft = Offset(left, top),
                size = frame,
                cornerRadius = CornerRadius(3.dp.toPx()),
            )
        }
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.62f),
            contentColor = Color.White,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp),
        ) {
            Text(
                text = "${formatDim(standard.widthMm)}×${formatDim(standard.heightMm)} mm",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

private fun formatDim(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString()
    else String.format(Locale.US, "%.1f", value)
