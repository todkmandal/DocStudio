package com.docstudio.feature.shop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.docstudio.core.image.QrCodeGenerator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopScreen(
    modifier: Modifier = Modifier,
    onOpenPrint: (projectId: String) -> Unit = {},
    onOpenEditor: (projectId: String) -> Unit = {},
    viewModel: ShopViewModel = hiltViewModel(),
) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                ShopEvent.Saved -> snackbarHostState.showSnackbar("Shop profile saved on this device")
                ShopEvent.SaveFailed -> snackbarHostState.showSnackbar("Could not save the profile. Please try again.")
                is ShopEvent.OpenPrint -> onOpenPrint(event.projectId)
                is ShopEvent.OpenEditor -> onOpenEditor(event.projectId)
                is ShopEvent.Message -> snackbarHostState.showSnackbar(event.text)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text("Shop profile & QR") }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        if (form.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Saved offline on this device. No login or account is needed.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = form.shopName,
                    onValueChange = viewModel::onShopNameChange,
                    label = { Text("Shop name") },
                    singleLine = true,
                    isError = form.isDirty && form.shopName.isBlank(),
                    supportingText = if (form.isDirty && form.shopName.isBlank()) {
                        { Text("Shop name is required") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.ownerName,
                    onValueChange = viewModel::onOwnerNameChange,
                    label = { Text("Owner name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.phone,
                    onValueChange = viewModel::onPhoneChange,
                    label = { Text("Phone") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.address,
                    onValueChange = viewModel::onAddressChange,
                    label = { Text("Address") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.footerNote,
                    onValueChange = viewModel::onFooterNoteChange,
                    label = { Text("Footer note (optional)") },
                    placeholder = { Text("e.g. Thank you for visiting!") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = viewModel::save,
                    enabled = form.canSave,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    if (form.isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(Icons.Rounded.Save, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Save profile")
                    }
                }

                ShopQrPreviewCard(
                    shopName = form.shopName,
                    ownerName = form.ownerName,
                    phone = form.phone,
                    address = form.address,
                    footerNote = form.footerNote,
                    relayIntakeUrl = form.relayIntakeUrl,
                    relayShopName = form.relayShopName,
                    isCreatingPoster = form.isCreatingPoster,
                    canCreateShopPoster = form.canCreateShopPoster,
                    canCreateIntakePoster = form.canCreateIntakePoster,
                    onCreateShopPoster = viewModel::createShopQrPoster,
                    onCreateIntakePoster = viewModel::createRelayIntakePoster,
                )
            }
        }
    }
}

@Composable
private fun ShopQrPreviewCard(
    shopName: String,
    ownerName: String,
    phone: String,
    address: String,
    footerNote: String,
    relayIntakeUrl: String,
    relayShopName: String,
    isCreatingPoster: Boolean,
    canCreateShopPoster: Boolean,
    canCreateIntakePoster: Boolean,
    onCreateShopPoster: (Boolean) -> Unit,
    onCreateIntakePoster: (Boolean) -> Unit,
) {
    val vCard = remember(shopName, ownerName, phone, address, footerNote) {
        shopVCardContent(shopName, ownerName, phone, address, footerNote)
    }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Shop QR & direct print",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Uses the fields above — scanning saves your contact, phone and address.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            QrPreview(
                content = vCard,
                label = "Shop details QR preview",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onCreateShopPoster(true) },
                    enabled = canCreateShopPoster && !isCreatingPoster,
                    modifier = Modifier.weight(1f),
                ) {
                    if (isCreatingPoster) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Print QR poster")
                    }
                }
                OutlinedButton(
                    onClick = { onCreateShopPoster(false) },
                    enabled = canCreateShopPoster && !isCreatingPoster,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Edit poster")
                }
            }
            Text(
                text = "Print QR poster opens Print Preview with the ready A4 poster; your saved default printer is pre-selected for direct printing.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (relayIntakeUrl.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Relay QR intake page",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Customers scan this QR to open the intake page, take a photo or pick a file, and send it to your Received files.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                QrPreview(
                    content = relayIntakeUrl,
                    label = "Relay intake QR preview · $relayShopName",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onCreateIntakePoster(true) },
                        enabled = canCreateIntakePoster && !isCreatingPoster,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Print intake QR")
                    }
                    OutlinedButton(
                        onClick = { onCreateIntakePoster(false) },
                        enabled = canCreateIntakePoster && !isCreatingPoster,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Edit poster")
                    }
                }
            } else {
                Text(
                    text = "Pair a cloud relay shop in Print Preview to add a customer intake QR here.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun QrPreview(
    content: String,
    label: String,
) {
    val bitmap = remember(content) {
        if (content.isBlank()) null else runCatching { QrCodeGenerator.encodeBitmap(content, 420) }.getOrNull()
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(176.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(androidx.compose.ui.graphics.Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = label,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = "Enter shop name to preview QR",
                    style = MaterialTheme.typography.labelSmall,
                    color = androidx.compose.ui.graphics.Color.DarkGray,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
