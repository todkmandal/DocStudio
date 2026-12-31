package com.docstudio.feature.settings

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.agent.AgentAddress
import com.docstudio.core.agent.AgentDiscovery
import com.docstudio.core.agent.AgentEndpoint
import com.docstudio.core.agent.AgentProtocol
import com.docstudio.core.agent.AgentSoftwareInfo
import com.docstudio.core.agent.AgentPrintersResponse
import com.docstudio.core.agent.DiscoveredAgent
import com.docstudio.core.agent.HttpAgentClient
import com.docstudio.core.agent.HttpRelayClient
import com.docstudio.core.agent.RelayAddress
import com.docstudio.core.datastore.AgentSettings
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.PrintDefaults
import com.docstudio.core.datastore.RelaySettings
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.datastore.ShopProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.RGBLuminanceSource
import java.io.File
import java.net.URLDecoder
import javax.inject.Inject

enum class SetupStep { SHOP, CONNECTION, AGENT, DEFAULTS }

data class SetupUiState(
    val step: SetupStep = SetupStep.SHOP,
    val isLoading: Boolean = true,
    val finished: Boolean = false,

    // Step 1 — shop profile
    val shopName: String = "",
    val ownerName: String = "",
    val phone: String = "",
    val address: String = "",
    val footerNote: String = "",
    val shopError: String? = null,
    val savingShop: Boolean = false,

    // Step 2 — offline / online mode + relay
    val connectionMode: ConnectionMode = ConnectionMode.OFFLINE,
    val relayLink: String = "",
    val relayUrl: String = "",
    val relayShopId: String = "",
    val relayIntakeCode: String = "",
    val relayShopName: String = "",
    val relayPaired: Boolean = false,
    val relayBusy: Boolean = false,
    val relayError: String? = null,
    val relayNotice: String? = null,
    val connectionError: String? = null,

    // Step 3 — PC agent, default printer, auto-start
    val agentHost: String = "",
    val agentPort: String = AgentProtocol.DEFAULT_PORT.toString(),
    val agentToken: String = "",
    val agentPaired: Boolean = false,
    val agentConnected: Boolean = false,
    val agentConnecting: Boolean = false,
    val agentName: String = "",
    val agentVersion: String = "",
    val agentError: String? = null,
    val agentNotice: String? = null,
    val discovered: List<DiscoveredAgent> = emptyList(),
    val discovering: Boolean = false,
    val discoverNotice: String? = null,
    val printers: List<com.docstudio.core.agent.AgentPrinter> = emptyList(),
    val selectedPrinter: String = "",
    val savedPrinter: String = "",
    val defaultPrinter: String = "",
    val software: AgentSoftwareInfo? = null,
    val installBusy: Boolean = false,
    val installError: String? = null,
    val installNotice: String? = null,
    val softwareBusy: Boolean = false,
    val softwareError: String? = null,
    val softwareNotice: String? = null,
    val shareFilePath: String? = null,
    val shareRequest: Int = 0,

    // Step 4 — editable print defaults
    val copies: Int = 1,
    val color: Boolean = true,
    val duplex: Boolean = false,
    val dpi: Int = PrintDefaults.DEFAULT_DPI,
    val finishBusy: Boolean = false,
    val finishError: String? = null,
) {
    val shopNameValid: Boolean get() = shopName.trim().isNotEmpty()
    val stepNumber: Int get() = step.ordinal + 1
    val relayFieldsStarted: Boolean
        get() = relayUrl.isNotBlank() || relayShopId.isNotBlank() || relayIntakeCode.isNotBlank()
    val canContinueConnection: Boolean
        get() = connectionMode == ConnectionMode.OFFLINE || !relayFieldsStarted || relayPaired
    val printDefaults: PrintDefaults
        get() = PrintDefaults(copies = copies, color = color, duplex = duplex, dpi = dpi).normalized()
}

/**
 * Drives the one-time full shop setup wizard: shop profile, offline/online
 * mode (and optional relay pairing), PC agent pairing with default printer and
 * auto-start install, and editable print defaults. Every step saves through
 * [SettingsRepository], so the same wizard can be reopened later from Settings.
 */
@HiltViewModel
class SetupViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state.asStateFlow()

    private val discovery = AgentDiscovery()

    init {
        viewModelScope.launch {
            val prefs = settingsRepository.appPreferences.first()
            val shop = settingsRepository.shopProfile.first()
            val relay = settingsRepository.relaySettings.first()
            val agent = settingsRepository.agentSettings.first()
            _state.update {
                it.copy(
                    isLoading = false,
                    shopName = shop.shopName,
                    ownerName = shop.ownerName,
                    phone = shop.phone,
                    address = shop.address,
                    footerNote = shop.footerNote,
                    connectionMode = prefs.connectionMode,
                    relayUrl = relay.baseUrl,
                    relayShopId = relay.shopId,
                    relayIntakeCode = relay.intakeCode,
                    relayShopName = relay.shopName,
                    relayPaired = relay.isPaired,
                    relayNotice = if (relay.isPaired) {
                        "Paired with ${relay.shopName.ifBlank { "relay shop" }}."
                    } else {
                        null
                    },
                    agentHost = agent.host,
                    agentPort = agent.port.toString(),
                    agentToken = agent.token,
                    agentName = agent.agentName,
                    agentPaired = agent.isPaired,
                    selectedPrinter = agent.printer,
                    copies = prefs.printDefaults.copies,
                    color = prefs.printDefaults.color,
                    duplex = prefs.printDefaults.duplex,
                    dpi = prefs.printDefaults.dpi,
                )
            }
            if (agent.isPaired) {
                connectAgent(agent.host, agent.port.toString(), agent.token, agent.agentName)
            }
        }
    }

    // ------------------------------------------------------------ step 1: shop

    fun onShopNameChange(value: String) = _state.update { it.copy(shopName = value, shopError = null) }
    fun onOwnerNameChange(value: String) = _state.update { it.copy(ownerName = value) }
    fun onPhoneChange(value: String) = _state.update { it.copy(phone = value) }
    fun onAddressChange(value: String) = _state.update { it.copy(address = value) }
    fun onFooterNoteChange(value: String) = _state.update { it.copy(footerNote = value) }

    fun submitShop() {
        val current = _state.value
        if (!current.shopNameValid) {
            _state.update { it.copy(shopError = "Enter your shop name to continue.") }
            return
        }
        if (current.savingShop) return
        _state.update { it.copy(savingShop = true, shopError = null) }
        viewModelScope.launch {
            try {
                settingsRepository.saveShopProfile(
                    ShopProfile(
                        shopName = current.shopName,
                        ownerName = current.ownerName,
                        phone = current.phone,
                        address = current.address,
                        footerNote = current.footerNote,
                    ),
                )
                _state.update {
                    it.copy(savingShop = false, step = SetupStep.CONNECTION, shopError = null)
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(savingShop = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        savingShop = false,
                        shopError = "Could not save shop details: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    // ------------------------------------------------------ step 2: mode + relay

    fun setConnectionMode(mode: ConnectionMode) {
        _state.update { it.copy(connectionMode = mode, connectionError = null) }
        viewModelScope.launch { settingsRepository.setConnectionMode(mode) }
    }

    fun onRelayLinkChange(value: String) {
        val parsed = RelayAddress.parseIntakeLink(value)
        _state.update {
            if (parsed != null) {
                it.copy(
                    relayLink = value,
                    relayUrl = parsed.baseUrl,
                    relayShopId = parsed.shopId,
                    relayIntakeCode = parsed.intakeCode,
                    relayPaired = false,
                    relayError = null,
                    relayNotice = "Intake link recognised. Tap Verify and save relay to finish pairing.",
                )
            } else {
                it.copy(relayLink = value)
            }
        }
    }

    fun onRelayUrlChange(value: String) = _state.update {
        it.copy(relayUrl = value, relayPaired = false, relayError = null, relayNotice = null)
    }

    fun onRelayShopIdChange(value: String) = _state.update {
        it.copy(relayShopId = value, relayPaired = false, relayError = null, relayNotice = null)
    }

    fun onRelayIntakeCodeChange(value: String) = _state.update {
        it.copy(relayIntakeCode = value.uppercase(), relayPaired = false, relayError = null, relayNotice = null)
    }

    fun verifyRelay() {
        val current = _state.value
        if (current.relayBusy) return
        val base = RelayAddress.normalizeBaseUrl(current.relayUrl)
        if (base == null) {
            _state.update { it.copy(relayError = "Enter the relay URL, for example https://relay.example.com.") }
            return
        }
        val shopId = RelayAddress.normalizeShopId(current.relayShopId)
        if (shopId == null) {
            _state.update { it.copy(relayError = "Enter the 8–32 character shop id from the relay setup sheet.") }
            return
        }
        val code = RelayAddress.normalizeIntakeCode(current.relayIntakeCode)
        if (code == null) {
            _state.update { it.copy(relayError = "Enter the intake code from the shop's relay link.") }
            return
        }
        _state.update { it.copy(relayBusy = true, relayError = null, relayNotice = null) }
        viewModelScope.launch {
            try {
                val client = HttpRelayClient(base, shopId)
                val ping = client.ping()
                if (!ping.isCompatible) {
                    _state.update {
                        it.copy(
                            relayBusy = false,
                            relayPaired = false,
                            relayError = "This relay uses protocol ${ping.protocol}, but the app needs protocol ${com.docstudio.core.agent.RelayProtocol.VERSION}.",
                        )
                    }
                    return@launch
                }
                val intake = client.intake(code)
                val stored = settingsRepository.relaySettings.first()
                val updated = stored.copy(
                    baseUrl = base,
                    shopId = shopId,
                    intakeCode = code,
                    shopName = intake.shop.name.trim(),
                )
                settingsRepository.saveRelaySettings(updated)
                _state.update {
                    it.copy(
                        relayBusy = false,
                        relayUrl = updated.baseUrl,
                        relayShopId = updated.shopId,
                        relayIntakeCode = updated.intakeCode,
                        relayShopName = updated.shopName,
                        relayPaired = true,
                        relayError = null,
                        relayNotice = "Paired with ${updated.shopName.ifBlank { "relay shop" }}.",
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(relayBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        relayBusy = false,
                        relayPaired = false,
                        relayError = error.message ?: "Could not pair with the relay shop.",
                    )
                }
            }
        }
    }

    fun submitConnection() {
        val current = _state.value
        if (!current.canContinueConnection) {
            _state.update {
                it.copy(
                    connectionError = "Verify and save the relay pairing, or clear those fields to add the relay later.",
                )
            }
            return
        }
        viewModelScope.launch {
            settingsRepository.setConnectionMode(current.connectionMode)
            _state.update {
                it.copy(
                    step = SetupStep.AGENT,
                    connectionError = null,
                    agentError = null,
                )
            }
            if (current.connectionMode == ConnectionMode.ONLINE && !current.relayPaired) {
                _state.update {
                    it.copy(
                        agentNotice = "Online mode is on. Add relay details anytime in Settings or Print preview.",
                    )
                }
            }
        }
    }

    // ------------------------------------------------------- step 3: PC agent

    fun onAgentHostChange(value: String) = _state.update {
        it.copy(agentHost = value, agentError = null, agentNotice = null)
    }

    fun onAgentPortChange(value: String) = _state.update {
        it.copy(agentPort = value.filter { ch -> ch.isDigit() }.take(5), agentError = null)
    }

    fun onAgentTokenChange(value: String) = _state.update {
        it.copy(agentToken = value.trim(), agentError = null)
    }

    /** Fills the manual fields from a discovered PC agent; the user still enters its token. */
    fun pickDiscovered(agent: DiscoveredAgent) {
        _state.update {
            it.copy(
                agentHost = agent.host,
                agentPort = agent.port.toString(),
                agentName = agent.name,
                discovered = emptyList(),
                discoverNotice = "Selected ${agent.name}. Enter the pairing token shown on the PC agent window.",
                agentError = null,
            )
        }
    }

    fun searchAgents() {
        if (_state.value.discovering) return
        _state.update { it.copy(discovering = true, discovered = emptyList(), discoverNotice = null) }
        viewModelScope.launch {
            try {
                val found = discovery.discover()
                _state.update {
                    it.copy(
                        discovering = false,
                        discovered = found,
                        discoverNotice = if (found.isEmpty()) {
                            "No PC agent found on this Wi-Fi. Start the agent on the shop PC, allow it through the firewall, or enter its address below."
                        } else {
                            null
                        },
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(discovering = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        discovering = false,
                        discoverNotice = "Could not search the local network: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    fun connectAgent() {
        val current = _state.value
        connectAgent(current.agentHost, current.agentPort, current.agentToken, current.agentName)
    }

    private fun connectAgent(hostInput: String, portText: String, tokenInput: String, displayName: String) {
        if (_state.value.agentConnecting) return
        val port = portText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (portText.isNotBlank() && (port == null || port !in 1..65535)) {
            _state.update { it.copy(agentError = "Enter a port between 1 and 65535.") }
            return
        }
        val parsed = AgentAddress.parse(hostInput, port ?: AgentProtocol.DEFAULT_PORT)
        if (parsed == null) {
            _state.update {
                it.copy(agentError = "Enter the PC address shown on the agent window, for example 192.168.1.5.")
            }
            return
        }
        val (host, resolvedPort) = parsed
        val token = tokenInput.trim()
        _state.update {
            it.copy(
                agentConnecting = true,
                agentError = null,
                agentNotice = null,
                installError = null,
                installNotice = null,
            )
        }
        viewModelScope.launch {
            try {
                val ping = HttpAgentClient(AgentEndpoint(host, resolvedPort, "")).ping()
                if (!ping.isCompatible) {
                    _state.update {
                        it.copy(
                            agentConnecting = false,
                            agentConnected = false,
                            agentError = "This PC agent uses protocol ${ping.protocol}, but the app needs protocol ${AgentProtocol.VERSION}. Update the agent on your PC.",
                        )
                    }
                    return@launch
                }
                if (ping.authRequired && token.isBlank()) {
                    _state.update {
                        it.copy(
                            agentConnecting = false,
                            agentConnected = false,
                            agentError = "Enter the pairing token shown on the PC agent window.",
                        )
                    }
                    return@launch
                }
                val client = HttpAgentClient(AgentEndpoint(host, resolvedPort, token))
                val response = client.printers()
                val preferred = preferredPrinter(response)
                val existing = _state.value.selectedPrinter
                val selection = existing.takeIf { name -> response.printers.any { it.name == name } }
                    ?: preferred.ifBlank { response.printers.firstOrNull()?.name.orEmpty() }
                val software = try {
                    client.software()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    null
                }
                val savedAgent = AgentSettings(
                    host = host,
                    port = resolvedPort,
                    token = token,
                    agentName = ping.name.ifBlank { displayName.trim() },
                    printer = selection,
                )
                settingsRepository.saveAgentSettings(savedAgent)
                _state.update {
                    it.copy(
                        agentConnecting = false,
                        agentPaired = true,
                        agentConnected = true,
                        agentHost = host,
                        agentPort = resolvedPort.toString(),
                        agentToken = token,
                        agentName = savedAgent.agentName,
                        agentVersion = ping.version,
                        agentError = null,
                        agentNotice = "Connected to ${savedAgent.agentName.ifBlank { host }}.",
                        discovered = emptyList(),
                        printers = response.printers,
                        savedPrinter = response.saved,
                        defaultPrinter = preferred,
                        selectedPrinter = selection,
                        software = software,
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(agentConnecting = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        agentConnecting = false,
                        agentConnected = false,
                        agentError = error.message ?: "Could not connect to the PC agent.",
                    )
                }
            }
        }
    }

    fun selectPrinter(name: String) {
        val current = _state.value
        if (current.printers.none { it.name == name }) return
        _state.update { it.copy(selectedPrinter = name, installError = null, installNotice = null) }
    }

    /**
     * Installs/enables auto-start for the PC agent and saves the selected
     * printer as the shop default, so jobs without a printer (including QR
     * intake jobs) print automatically on it.
     */
    fun installAgentSoftware() {
        val snapshot = _state.value
        if (!snapshot.agentConnected || snapshot.installBusy) return
        val printer = snapshot.selectedPrinter.ifBlank { snapshot.savedPrinter }
        viewModelScope.launch {
            _state.update { it.copy(installBusy = true, installError = null, installNotice = null) }
            try {
                val client = HttpAgentClient(
                    AgentEndpoint(snapshot.agentHost, snapshot.agentPort.toIntOrNull() ?: AgentProtocol.DEFAULT_PORT, snapshot.agentToken),
                )
                val result = client.installSoftware(printer)
                val saved = result.defaultPrinter.ifBlank { printer }
                val stored = settingsRepository.agentSettings.first()
                if (stored.isPaired) {
                    settingsRepository.saveAgentSettings(stored.copy(printer = saved))
                }
                var notice = result.message.ifBlank {
                    "PC agent auto-start is enabled. It will start automatically when the PC logs in."
                }
                if (saved.isNotBlank()) notice += " Default printer: $saved."
                if (result.autostartPath.isNotBlank()) notice += " Auto-start entry: ${result.autostartPath}"
                _state.update {
                    it.copy(
                        installBusy = false,
                        software = result.software ?: it.software,
                        savedPrinter = saved.ifBlank { it.savedPrinter },
                        defaultPrinter = saved.ifBlank { it.defaultPrinter },
                        installError = null,
                        installNotice = notice,
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(installBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        installBusy = false,
                        installError = error.message ?: "Could not install the PC agent software.",
                    )
                }
            }
        }
    }

    /**
     * Downloads the running PC agent executable (from the paired agent's own
     * /api/v1/software/download endpoint) into the phone's Downloads folder,
     * so the shop PC software can be fetched and copied from the app itself.
     */
    fun downloadAgentSoftware() {
        val snapshot = _state.value
        if (!snapshot.agentConnected || snapshot.softwareBusy) return
        viewModelScope.launch {
            _state.update { it.copy(softwareBusy = true, softwareError = null, softwareNotice = null) }
            try {
                val (bytes, name) = fetchAgentBytes(snapshot)
                val where = withContext(Dispatchers.IO) { saveAgentToDownloads(bytes, name) }
                _state.update {
                    it.copy(
                        softwareBusy = false,
                        softwareNotice = "PC agent download ho gaya: $where",
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(softwareBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        softwareBusy = false,
                        softwareError = error.message ?: "PC agent download nahi ho paya.",
                    )
                }
            }
        }
    }

    /** Downloads the agent executable and queues it for the Android share sheet. */
    fun shareAgentSoftware() {
        val snapshot = _state.value
        if (!snapshot.agentConnected || snapshot.softwareBusy) return
        viewModelScope.launch {
            _state.update { it.copy(softwareBusy = true, softwareError = null, softwareNotice = null) }
            try {
                val (bytes, name) = fetchAgentBytes(snapshot)
                val file = withContext(Dispatchers.IO) { writeAgentCache(bytes, name) }
                _state.update {
                    it.copy(
                        softwareBusy = false,
                        shareFilePath = file.absolutePath,
                        shareRequest = it.shareRequest + 1,
                        softwareNotice = "PC agent file ready hai — share sheet khul raha hai.",
                    )
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(softwareBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        softwareBusy = false,
                        softwareError = error.message ?: "PC agent share ke liye ready nahi ho paya.",
                    )
                }
            }
        }
    }

    private suspend fun fetchAgentBytes(snapshot: SetupUiState): Pair<ByteArray, String> {
        val stored = settingsRepository.agentSettings.first()
        val host = snapshot.agentHost.ifBlank { stored.host }
        val port = snapshot.agentPort.toIntOrNull() ?: stored.port.takeIf { it > 0 } ?: AgentProtocol.DEFAULT_PORT
        val token = snapshot.agentToken.ifBlank { stored.token }
        val client = HttpAgentClient(AgentEndpoint(host, port, token))
        val bytes = withContext(Dispatchers.IO) { client.downloadSoftware() }
        if (bytes.isEmpty()) throw IllegalStateException("Agent se khaali file mili.")
        val infoName = snapshot.software?.fileName?.trim().orEmpty()
        val name = infoName.ifBlank { "docstudio-agent.exe" }.substringAfterLast('/').substringAfterLast('\\')
        return bytes to name.ifBlank { "docstudio-agent.exe" }
    }

    private fun saveAgentToDownloads(bytes: ByteArray, name: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DocStudio")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Downloads folder me file nahi ban payi.")
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Download file likh nahi paye.")
            return "Downloads/DocStudio/$name"
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir, "DocStudio")
            .apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file.absolutePath
    }

    private fun writeAgentCache(bytes: ByteArray, name: String): File {
        val dir = File(context.cacheDir, "shared-agent").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file
    }

    // ---------------------------------------------------- QR pairing (simple connect)

    /**
     * Connects from a pairing code shown by the PC agent (PC editor →
     * "Mobile pairing QR"). Accepts the full payload
     * `docstudio-agent://pair?host=..&port=..&token=..&name=..` or a bare
     * `host=..&port=..&token=..` query string. No camera permission needed.
     */
    fun connectFromPairingCode(code: String) {
        val parsed = parsePairingCode(code)
        if (parsed == null) {
            _state.update {
                it.copy(agentError = "Ye pairing code samajh nahi aaya. PC editor se QR ke neeche wala code copy karo.")
            }
            return
        }
        _state.update {
            it.copy(
                agentHost = parsed.host,
                agentPort = parsed.port.toString(),
                agentToken = parsed.token,
                agentError = null,
                agentNotice = null,
            )
        }
        connectAgent()
    }

    /** Decodes a pairing QR from a gallery photo of the PC screen (no camera permission). */
    fun onPairingQrImage(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(agentConnecting = true, agentError = null) }
            try {
                val text = withContext(Dispatchers.IO) { decodeQrFromImage(uri) }
                _state.update { it.copy(agentConnecting = false) }
                if (text.isNullOrBlank()) {
                    _state.update {
                        it.copy(agentError = "Photo se QR code nahi mila. PC screen ki saaf photo lekar dobara try karo.")
                    }
                } else {
                    connectFromPairingCode(text)
                }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(agentConnecting = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        agentConnecting = false,
                        agentError = error.message ?: "QR photo padh nahi paye.",
                    )
                }
            }
        }
    }

    private fun decodeQrFromImage(uri: Uri): String? {
        val options = BitmapFactory.Options().apply { inSampleSize = 2 }
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val reader = MultiFormatReader()
            reader.decode(BinaryBitmap(HybridBinarizer(source)))?.text
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private data class PairingCode(val host: String, val port: Int, val token: String)

    private fun parsePairingCode(code: String): PairingCode? {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return null
        fun param(key: String): String? {
            val match = Regex("""(?:^|[?&\s])$key=([^&\s]+)""").find(trimmed) ?: return null
            return runCatching { URLDecoder.decode(match.groupValues[1], "UTF-8") }.getOrNull()
        }
        val host = param("host")?.trim().orEmpty()
        val token = param("token")?.trim().orEmpty()
        val port = param("port")?.trim()?.toIntOrNull() ?: AgentProtocol.DEFAULT_PORT
        if (host.isBlank() || token.isBlank() || port !in 1..65535) return null
        return PairingCode(host = host.substringBefore("://").substringBefore('/'), port = port, token = token)
    }

    // -------------------------------------------------------- step 4: defaults

    fun setCopies(value: Int) = _state.update {
        it.copy(copies = value.coerceIn(1, PrintDefaults.MAX_COPIES))
    }

    fun setColor(value: Boolean) = _state.update { it.copy(color = value) }
    fun setDuplex(value: Boolean) = _state.update { it.copy(duplex = value) }

    fun setDpi(value: Int) {
        if (value !in PrintDefaults.DPI_OPTIONS) return
        _state.update { it.copy(dpi = value) }
    }

    fun finish() {
        val current = _state.value
        if (current.finishBusy) return
        _state.update { it.copy(finishBusy = true, finishError = null) }
        viewModelScope.launch {
            try {
                settingsRepository.savePrintDefaults(current.printDefaults)
                settingsRepository.setConnectionMode(current.connectionMode)
                if (current.shopNameValid) {
                    settingsRepository.saveShopProfile(
                        ShopProfile(
                            shopName = current.shopName,
                            ownerName = current.ownerName,
                            phone = current.phone,
                            address = current.address,
                            footerNote = current.footerNote,
                        ),
                    )
                }
                settingsRepository.setSetupCompleted(true)
                _state.update { it.copy(finishBusy = false, finished = true) }
            } catch (cancellation: CancellationException) {
                _state.update { it.copy(finishBusy = false) }
                throw cancellation
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        finishBusy = false,
                        finishError = "Could not finish setup: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------- navigation

    /** Moves from the PC agent step to the defaults step; the PC agent stays optional. */
    fun goToDefaults() {
        _state.update {
            it.copy(
                step = SetupStep.DEFAULTS,
                installError = null,
                finishError = null,
            )
        }
    }

    fun back() {
        val current = _state.value
        _state.update {
            it.copy(
                step = when (current.step) {
                    SetupStep.SHOP -> SetupStep.SHOP
                    SetupStep.CONNECTION -> SetupStep.SHOP
                    SetupStep.AGENT -> SetupStep.CONNECTION
                    SetupStep.DEFAULTS -> SetupStep.AGENT
                },
                shopError = null,
                connectionError = null,
                finishError = null,
            )
        }
    }

    private fun preferredPrinter(response: AgentPrintersResponse): String {
        val declared = response.preferredName.trim()
        if (declared.isNotEmpty()) return declared
        val flagged = response.printers.firstOrNull { it.isDefault }?.name
        return flagged ?: response.printers.firstOrNull()?.name.orEmpty()
    }
}
