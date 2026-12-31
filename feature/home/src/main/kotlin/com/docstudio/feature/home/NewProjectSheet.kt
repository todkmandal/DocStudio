package com.docstudio.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Portrait
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.docstudio.core.templates.IdCardTemplate
import com.docstudio.core.templates.PassportStandard
import com.docstudio.core.templates.PassportStandardCatalog
import com.docstudio.core.templates.SheetPaper
import com.docstudio.core.templates.SheetSize
import com.docstudio.core.templates.passportSheetCapacity
import com.docstudio.core.templates.toSheetSize

private enum class NewDocumentMode { CHOOSE, PASSPORT, ID_CARD, QR_POSTER }

/**
 * Bottom sheet opened from the Home "New document" button. Offers a blank
 * project plus the Phase 2 templates: passport photo sheet, ID card front/back
 * sheet and QR poster.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewProjectSheet(
    onDismiss: () -> Unit,
    onCreateBlank: () -> Unit,
    onCreatePassportSheet: (PassportStandard, SheetSize) -> Unit,
    onCreateIdCardSheet: (IdCardTemplate) -> Unit,
    onCreateQrPoster: (QrPosterDraft) -> Unit,
    onConvertOffice: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mode by remember { mutableStateOf(NewDocumentMode.CHOOSE) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (mode) {
                NewDocumentMode.CHOOSE -> ChooseModeContent(
                    onCreateBlank = onCreateBlank,
                    onSelectMode = { mode = it },
                    onConvertOffice = onConvertOffice,
                )
                NewDocumentMode.PASSPORT -> PassportSheetForm(
                    onBack = { mode = NewDocumentMode.CHOOSE },
                    onCreate = onCreatePassportSheet,
                )
                NewDocumentMode.ID_CARD -> IdCardForm(
                    onBack = { mode = NewDocumentMode.CHOOSE },
                    onCreate = onCreateIdCardSheet,
                )
                NewDocumentMode.QR_POSTER -> QrPosterForm(
                    onBack = { mode = NewDocumentMode.CHOOSE },
                    onCreate = onCreateQrPoster,
                )
            }
        }
    }
}

@Composable
private fun ChooseModeContent(
    onCreateBlank: () -> Unit,
    onSelectMode: (NewDocumentMode) -> Unit,
    onConvertOffice: () -> Unit,
) {
    Text(
        text = "New document",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
    )
    Text(
        text = "Start from a blank page or a ready-made template.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TemplateOption(
        icon = Icons.Rounded.Description,
        title = "Blank document",
        subtitle = "Empty page with the full editing toolkit",
        onClick = onCreateBlank,
    )
    TemplateOption(
        icon = Icons.Rounded.UploadFile,
        title = "Convert Office to PDF (PC agent)",
        subtitle = "Pick a Word/Excel/PowerPoint file and convert it to PDF via your paired PC agent",
        onClick = onConvertOffice,
    )
    TemplateOption(
        icon = Icons.Rounded.Portrait,
        title = "Passport photo sheet",
        subtitle = "All countries with official-requirement preview, custom sheet size and one-photo auto-fill",
        onClick = { onSelectMode(NewDocumentMode.PASSPORT) },
    )
    TemplateOption(
        icon = Icons.Rounded.Badge,
        title = "ID card sheet (front & back)",
        subtitle = "Aadhaar or PAN at actual card size with FRONT and BACK frames",
        onClick = { onSelectMode(NewDocumentMode.ID_CARD) },
    )
    TemplateOption(
        icon = Icons.Rounded.QrCode2,
        title = "QR poster",
        subtitle = "Printable A4 poster with shop title and an offline QR code",
        onClick = { onSelectMode(NewDocumentMode.QR_POSTER) },
    )
}

@Composable
private fun TemplateOption(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConfigHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ConfigLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ConfigHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PassportSheetForm(
    onBack: () -> Unit,
    onCreate: (PassportStandard, SheetSize) -> Unit,
) {
    var standard by remember { mutableStateOf(PassportStandardCatalog.default) }
    var query by remember { mutableStateOf("") }
    var selectedPreset by remember { mutableStateOf(SheetPaper.A4) }
    var customMode by remember { mutableStateOf(false) }
    var customWidth by remember { mutableStateOf("210") }
    var customHeight by remember { mutableStateOf("297") }
    var customPhotoMode by remember { mutableStateOf(false) }
    var photoUnit by remember { mutableStateOf("CM") }
    var customPhotoW by remember { mutableStateOf("3.5") }
    var customPhotoH by remember { mutableStateOf("4.5") }
    var customDpi by remember { mutableStateOf("300") }

    val customW = customWidth.trim().toDoubleOrNull()
    val customH = customHeight.trim().toDoubleOrNull()
    val customValid = customW != null && customH != null &&
        customW in SheetSize.MIN_SIDE_MM..SheetSize.MAX_SIDE_MM &&
        customH in SheetSize.MIN_SIDE_MM..SheetSize.MAX_SIDE_MM
    val sheet = if (customMode && customValid) {
        SheetSize.custom(customW!!, customH!!)
    } else {
        selectedPreset.toSheetSize()
    }
    val dpiValue = customDpi.trim().toIntOrNull()?.coerceIn(72, 1200) ?: 300
    fun unitToMm(value: Double): Double = when (photoUnit) {
        "CM" -> value * 10.0
        "Inch" -> value * 25.4
        "PX" -> value / dpiValue * 25.4
        else -> value
    }
    val photoW = customPhotoW.trim().replace(',', '.').toDoubleOrNull()?.let { unitToMm(it) }
    val photoH = customPhotoH.trim().replace(',', '.').toDoubleOrNull()?.let { unitToMm(it) }
    val customPhotoValid = photoW != null && photoH != null &&
        photoW in 10.0..200.0 && photoH in 10.0..200.0
    val effectiveStandard = if (customPhotoMode && customPhotoValid) {
        PassportStandard(
            id = "custom-photo",
            countryCode = "XX",
            countryName = "Custom",
            documentLabel = "Photo",
            widthMm = photoW!!,
            heightMm = photoH!!,
            headMinMm = photoH!! * 0.65,
            headMaxMm = photoH!! * 0.8,
            headNote = "Custom size ${SheetSize.formatSheetMm(photoW!!)} × ${SheetSize.formatSheetMm(photoH!!)} mm",
            backgroundNote = "plain background (confirm the requirement)",
            officialNote = "Custom photo size entered by the operator: " +
                "${SheetSize.formatSheetMm(photoW!!)} × ${SheetSize.formatSheetMm(photoH!!)} mm. " +
                "Confirm the latest requirement with the concerned authority before printing.",
            officialSourceName = "Custom size",
            officialSourceUrl = "",
        )
    } else {
        standard
    }
    val capacity = if ((customMode && !customValid) || (customPhotoMode && !customPhotoValid)) {
        0
    } else {
        passportSheetCapacity(effectiveStandard, sheet)
    }

    ConfigHeader("Passport photo sheet", onBack)
    ConfigLabel("Photo size")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FilterChip(
            selected = !customPhotoMode,
            onClick = { customPhotoMode = false },
            label = { Text("Country preset") },
        )
        FilterChip(
            selected = customPhotoMode,
            onClick = { customPhotoMode = true },
            label = { Text("Custom photo size") },
        )
    }
    if (customPhotoMode) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf("CM", "MM", "Inch", "PX").forEach { unit ->
                FilterChip(
                    selected = photoUnit == unit,
                    onClick = { photoUnit = unit },
                    label = { Text(unit) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = customPhotoW,
                onValueChange = { value ->
                    if (value.length <= 7 && value.all { it.isDigit() || it == '.' || it == ',' }) customPhotoW = value
                },
                label = { Text("Width ($photoUnit)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = customPhotoH,
                onValueChange = { value ->
                    if (value.length <= 7 && value.all { it.isDigit() || it == '.' || it == ',' }) customPhotoH = value
                },
                label = { Text("Height ($photoUnit)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = customDpi,
                onValueChange = { value ->
                    if (value.length <= 4 && value.all { it.isDigit() }) customDpi = value
                },
                label = { Text("DPI (PX unit ke liye)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (customPhotoValid) {
            ConfigHint(
                "Custom photo: ${SheetSize.formatSheetMm(photoW!!)} × ${SheetSize.formatSheetMm(photoH!!)} mm — " +
                    "jitne photo sheet par fit honge utne automatic ban jayenge.",
            )
        } else {
            ConfigHint("Enter a valid custom photo size (10–200 mm). PX me size selected DPI par convert hoga.")
        }
    } else {
        ConfigLabel("Country / photo standard")
        PassportStandardPicker(
            selected = standard,
            query = query,
            onQueryChange = { query = it },
            onSelect = { standard = it },
        )
        PassportRequirementPreview(standard = standard)
    }

    ConfigLabel("Sheet size")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SheetPaper.entries.forEach { option ->
            FilterChip(
                selected = !customMode && selectedPreset == option,
                onClick = {
                    customMode = false
                    selectedPreset = option
                },
                label = { Text(option.displayName) },
            )
        }
        FilterChip(
            selected = customMode,
            onClick = { customMode = true },
            label = { Text("Custom") },
        )
    }
    if (customMode) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = customWidth,
                onValueChange = { value ->
                    if (value.length <= 6 && value.all { it.isDigit() || it == '.' }) customWidth = value
                },
                label = { Text("Width (mm)") },
                singleLine = true,
                isError = customWidth.isNotBlank() && (customW == null ||
                    customW !in SheetSize.MIN_SIDE_MM..SheetSize.MAX_SIDE_MM),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = customHeight,
                onValueChange = { value ->
                    if (value.length <= 6 && value.all { it.isDigit() || it == '.' }) customHeight = value
                },
                label = { Text("Height (mm)") },
                singleLine = true,
                isError = customHeight.isNotBlank() && (customH == null ||
                    customH !in SheetSize.MIN_SIDE_MM..SheetSize.MAX_SIDE_MM),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        ConfigHint(
            "${SheetSize.MIN_SIDE_MM.toInt()}–${SheetSize.MAX_SIDE_MM.toInt()} mm allowed. " +
                "The custom page size is saved in the project and used for export, share and print.",
        )
    }
    ConfigHint(
        when {
            customPhotoMode && !customPhotoValid -> "Enter a valid custom photo size."
            customMode && !customValid -> "Enter a valid custom width and height in millimetres."
            capacity > 0 -> "Fits $capacity photos on one sheet (${sheet.displayName}). " +
                "After creating, add one photo in the editor — all frames fill automatically; " +
                "edits sync to every linked frame, and you can replace any single frame with a different photo."
            else -> "This photo size does not fit on ${sheet.displayName}. Choose A4 or a larger custom sheet."
        },
    )
    ConfigHint("Photo rules can change — confirm the latest requirement with the concerned authority.")
    Button(
        onClick = { onCreate(effectiveStandard, sheet) },
        enabled = capacity > 0,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Rounded.Portrait, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Create passport sheet")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdCardForm(
    onBack: () -> Unit,
    onCreate: (IdCardTemplate) -> Unit,
) {
    var template by remember { mutableStateOf(IdCardTemplate.AADHAAR) }
    ConfigHeader("ID card sheet", onBack)
    ConfigLabel("Card")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IdCardTemplate.entries.forEach { option ->
            FilterChip(
                selected = option == template,
                onClick = { template = option },
                label = { Text(option.displayName) },
            )
        }
    }
    ConfigHint("Front and back are placed at the actual card size (85.6 × 54 mm) on A4 with FRONT and BACK frames and print-at-100% instructions.")
    ConfigHint("After creating, add the front scan, select it and tap \"Front\" under Template frames. Repeat with the back scan and \"Back\".")
    Button(
        onClick = { onCreate(template) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Rounded.Badge, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Create ID card sheet")
    }
}

@Composable
private fun QrPosterForm(
    onBack: () -> Unit,
    onCreate: (QrPosterDraft) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var subtitle by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var caption by remember { mutableStateOf("") }
    var footer by remember { mutableStateOf("") }
    ConfigHeader("QR poster", onBack)
    OutlinedTextField(
        value = title,
        onValueChange = { title = it },
        label = { Text("Title (shop or offer)") },
        placeholder = { Text("e.g. Sharma Cyber Café") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = subtitle,
        onValueChange = { subtitle = it },
        label = { Text("Subtitle (optional)") },
        placeholder = { Text("e.g. Scan for UPI payment") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = content,
        onValueChange = { content = it },
        label = { Text("QR content (required)") },
        placeholder = { Text("UPI ID, link, phone or text") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = caption,
        onValueChange = { caption = it },
        label = { Text("Caption (optional)") },
        placeholder = { Text("Scan to open") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = footer,
        onValueChange = { footer = it },
        label = { Text("Footer (optional)") },
        placeholder = { Text("Address, phone or timing") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    ConfigHint("Printed on A4 with a 118 mm QR code. The QR code is generated offline on this device.")
    Button(
        onClick = {
            onCreate(
                QrPosterDraft(
                    title = title,
                    subtitle = subtitle,
                    content = content,
                    caption = caption,
                    footer = footer,
                ),
            )
        },
        enabled = content.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Create QR poster")
    }
}
