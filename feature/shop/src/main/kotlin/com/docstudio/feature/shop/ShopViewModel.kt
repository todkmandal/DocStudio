package com.docstudio.feature.shop

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.common.coroutines.DefaultDispatcher
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.datastore.ShopProfile
import com.docstudio.core.files.AssetStore
import com.docstudio.core.image.QrCodeGenerator
import com.docstudio.core.model.newDocumentId
import com.docstudio.core.templates.QrPosterContent
import com.docstudio.core.templates.buildQrPosterProject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ShopFormState(
    val isLoading: Boolean = true,
    val shopName: String = "",
    val ownerName: String = "",
    val phone: String = "",
    val address: String = "",
    val footerNote: String = "",
    val relayIntakeUrl: String = "",
    val relayShopName: String = "",
    val isSaving: Boolean = false,
    val isDirty: Boolean = false,
    val isCreatingPoster: Boolean = false,
) {
    val canSave: Boolean get() = !isLoading && !isSaving && isDirty && shopName.isNotBlank()
    val canCreateShopPoster: Boolean get() = !isLoading && !isCreatingPoster && shopName.isNotBlank()
    val canCreateIntakePoster: Boolean get() = !isLoading && !isCreatingPoster && relayIntakeUrl.isNotBlank()
}

sealed interface ShopEvent {
    data object Saved : ShopEvent
    data object SaveFailed : ShopEvent
    data class OpenPrint(val projectId: String) : ShopEvent
    data class OpenEditor(val projectId: String) : ShopEvent
    data class Message(val text: String) : ShopEvent
}

/** Builds a scannable vCard from the shop details; pure so it is easy to unit test. */
fun shopVCardContent(
    shopName: String,
    ownerName: String = "",
    phone: String = "",
    address: String = "",
    footerNote: String = "",
): String {
    fun clean(value: String): String = value.trim().replace("\n", " ").replace(";", ",")
    val name = clean(shopName)
    if (name.isEmpty()) return ""
    return buildString {
        appendLine("BEGIN:VCARD")
        appendLine("VERSION:3.0")
        appendLine("FN:$name")
        if (clean(ownerName).isNotEmpty()) appendLine("N:${clean(ownerName)};;;;")
        appendLine("ORG:$name")
        if (clean(phone).isNotEmpty()) appendLine("TEL;TYPE=WORK,VOICE:${clean(phone)}")
        if (clean(address).isNotEmpty()) appendLine("ADR;TYPE=WORK:;;${clean(address)};;;;")
        if (clean(footerNote).isNotEmpty()) appendLine("NOTE:${clean(footerNote)}")
        append("END:VCARD")
    }
}

@HiltViewModel
class ShopViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val projectRepository: ProjectRepository,
    private val assetStore: AssetStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val _form = MutableStateFlow(ShopFormState())
    val form: StateFlow<ShopFormState> = _form.asStateFlow()

    private val _events = MutableSharedFlow<ShopEvent>(extraBufferCapacity = 2)
    val events: SharedFlow<ShopEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            val profile = settingsRepository.shopProfile.first()
            val relay = settingsRepository.relaySettings.first()
            _form.update { state ->
                state.copy(
                    isLoading = false,
                    shopName = profile.shopName,
                    ownerName = profile.ownerName,
                    phone = profile.phone,
                    address = profile.address,
                    footerNote = profile.footerNote,
                    relayIntakeUrl = relay.intakeUrl,
                    relayShopName = relay.shopName,
                    isDirty = false,
                )
            }
        }
    }

    fun onShopNameChange(value: String) = edit { copy(shopName = value) }
    fun onOwnerNameChange(value: String) = edit { copy(ownerName = value) }
    fun onPhoneChange(value: String) = edit { copy(phone = value) }
    fun onAddressChange(value: String) = edit { copy(address = value) }
    fun onFooterNoteChange(value: String) = edit { copy(footerNote = value) }

    private inline fun edit(transform: ShopFormState.() -> ShopFormState) {
        _form.update { current ->
            if (current.isLoading || current.isSaving) current
            else current.transform().copy(isDirty = true)
        }
    }

    fun save() {
        val current = _form.value
        if (!current.canSave) return
        viewModelScope.launch {
            _form.update { it.copy(isSaving = true) }
            try {
                settingsRepository.saveShopProfile(current.toProfile())
                _form.update { it.copy(isSaving = false, isDirty = false) }
                _events.tryEmit(ShopEvent.Saved)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _form.update { it.copy(isSaving = false) }
                _events.tryEmit(ShopEvent.SaveFailed)
            }
        }
    }

    /** Creates a printable QR poster from the current shop details. */
    fun createShopQrPoster(openPrint: Boolean = true) {
        val current = _form.value
        if (current.shopName.isBlank()) {
            _events.tryEmit(ShopEvent.Message("Enter a shop name first."))
            return
        }
        val content = shopVCardContent(
            shopName = current.shopName,
            ownerName = current.ownerName,
            phone = current.phone,
            address = current.address,
            footerNote = current.footerNote,
        )
        val details = listOf(current.phone.trim(), current.address.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        val footer = listOf(details, current.footerNote.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        val subtitle = listOf(current.ownerName.trim().let { if (it.isEmpty()) "" else "Proprietor: $it" }, "Scan to save contact & directions")
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        createPoster(
            title = current.shopName.trim(),
            subtitle = subtitle,
            content = content,
            caption = "Scan to save our shop details",
            footer = footer,
            openPrint = openPrint,
        )
    }

    /** Creates a QR intake poster for the paired relay shop (camera/file upload page). */
    fun createRelayIntakePoster(openPrint: Boolean = true) {
        val current = _form.value
        if (current.relayIntakeUrl.isBlank()) {
            _events.tryEmit(ShopEvent.Message("Pair a cloud relay shop in Print preview first."))
            return
        }
        // Shop details ride along in the QR link so the customer's page opens
        // as a branded shop page (name, owner, phone, address, note).
        fun enc(value: String) = java.net.URLEncoder.encode(value.trim(), "UTF-8")
        val base = current.relayIntakeUrl.trim()
        val brandQuery = listOf(
            "shop" to current.shopName.ifBlank { current.relayShopName },
            "owner" to current.ownerName,
            "phone" to current.phone,
            "addr" to current.address,
            "note" to current.footerNote,
        ).filter { it.second.isNotBlank() }
            .joinToString("&") { "${it.first}=${enc(it.second)}" }
        val content = if (brandQuery.isEmpty() || base.contains("shop=")) {
            base
        } else {
            base + (if (base.contains('?')) "&" else "?") + brandQuery
        }
        val footerDetails = listOf(current.phone.trim(), current.address.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        createPoster(
            title = current.shopName.ifBlank { current.relayShopName }.ifBlank { "DocStudio" },
            subtitle = "Scan this QR code & send your file directly to our shop",
            content = content,
            caption = "Instant upload · Secure · Print-ready",
            footer = listOf(footerDetails, "Files auto-delete within 24 hours")
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            openPrint = openPrint,
        )
    }

    private fun createPoster(
        title: String,
        subtitle: String,
        content: String,
        caption: String,
        footer: String,
        openPrint: Boolean,
    ) {
        if (_form.value.isCreatingPoster) return
        viewModelScope.launch {
            _form.update { it.copy(isCreatingPoster = true) }
            try {
                val projectId = newDocumentId()
                val png = withContext(defaultDispatcher) {
                    QrCodeGenerator.encodeToPng(content, QR_PNG_SIZE)
                }
                if (png == null) {
                    _events.tryEmit(ShopEvent.Message("This shop text is too long to fit in a QR code."))
                    return@launch
                }
                val stored = assetStore.storeBytes(projectId, png, "shop-qr.png", "image/png")
                val project = buildQrPosterProject(
                    projectId = projectId,
                    content = QrPosterContent(
                        title = title,
                        subtitle = subtitle,
                        caption = caption,
                        footer = footer,
                        qrAssetPath = stored.relativePath,
                    ),
                )
                val details = projectRepository.saveProject(project)
                _events.tryEmit(
                    if (openPrint) ShopEvent.OpenPrint(details.project.id)
                    else ShopEvent.OpenEditor(details.project.id),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _events.tryEmit(ShopEvent.Message("Could not create the QR poster."))
            } finally {
                _form.update { it.copy(isCreatingPoster = false) }
            }
        }
    }

    private fun ShopFormState.toProfile(): ShopProfile = ShopProfile(
        shopName = shopName,
        ownerName = ownerName,
        phone = phone,
        address = address,
        footerNote = footerNote,
    )

    private companion object {
        const val QR_PNG_SIZE = 1024
    }
}
