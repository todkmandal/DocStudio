package com.docstudio.feature.settings

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.agent.AgentEndpoint
import com.docstudio.core.agent.AgentProtocol
import com.docstudio.core.agent.HttpAgentClient
import com.docstudio.core.datastore.AgentSettings
import com.docstudio.core.datastore.ConnectionMode
import com.docstudio.core.datastore.PrintDefaults
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.datastore.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class SettingsUiState(
    val isLoading: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val connectionMode: ConnectionMode = ConnectionMode.OFFLINE,
    val printDefaults: PrintDefaults = PrintDefaults(),
    val setupCompleted: Boolean = false,
    val agentPaired: Boolean = false,
    val relayPaired: Boolean = false,
    val relayShopName: String = "",
    val agentHost: String = "",
    val agentPort: Int = 0,
    val agentName: String = "",
    val relayBaseUrl: String = "",
    val relayShopId: String = "",
)

/** GitHub Release par PC agent ka direct download link (Settings se copy hota hai). */
const val PC_AGENT_DOWNLOAD_URL =
    "https://github.com/todkmandal/DocStudio/releases/latest/download/docstudio-agent-windows-amd64.exe"

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val appContext = context.applicationContext

    val currentVersionName: String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
    }.getOrNull().orEmpty().ifBlank { "0.2.0" }

    private val currentVersionCode: Long = runCatching {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(2L)

    private val _updateState = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Checking)
    val updateState: StateFlow<UpdateCheckState> = _updateState.asStateFlow()

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.appPreferences,
        settingsRepository.agentSettings,
        settingsRepository.relaySettings,
    ) { prefs, agent, relay ->
        SettingsUiState(
            isLoading = false,
            themeMode = prefs.themeMode,
            connectionMode = prefs.connectionMode,
            printDefaults = prefs.printDefaults,
            setupCompleted = prefs.setupCompleted,
            agentPaired = agent.isPaired,
            relayPaired = relay.isPaired,
            relayShopName = relay.shopName,
            agentHost = agent.host,
            agentPort = agent.port,
            agentName = agent.agentName,
            relayBaseUrl = relay.baseUrl,
            relayShopId = relay.shopId,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SettingsUiState(),
    )

    init {
        // Automatic check as soon as Settings opens; no button press needed.
        checkForUpdates()
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setConnectionMode(mode: ConnectionMode) {
        viewModelScope.launch {
            settingsRepository.setConnectionMode(mode)
        }
    }

    fun updatePrintDefaults(transform: (PrintDefaults) -> PrintDefaults) {
        val current = uiState.value.printDefaults.normalized()
        val updated = transform(current).normalized()
        if (updated == current) return
        viewModelScope.launch {
            settingsRepository.savePrintDefaults(updated)
        }
    }

    /** Checks the configured manifest URL and, when paired, the cloud relay. */
    fun checkForUpdates() {
        if (updateJobActive) return
        updateJobActive = true
        viewModelScope.launch {
            _updateState.value = UpdateCheckState.Checking
            try {
                val urls = buildList {
                    BuildConfig.UPDATE_MANIFEST_URL.trim().takeIf { it.isNotEmpty() }?.let(::add)
                    val relay = settingsRepository.relaySettings.first()
                    if (relay.baseUrl.isNotBlank()) {
                        add(relay.baseUrl.trimEnd('/') + "/app/version.json")
                    }
                }.distinct()
                if (urls.isEmpty()) {
                    _updateState.value = UpdateCheckState.NoSource
                    return@launch
                }
                var lastError: String? = null
                for (urlText in urls) {
                    try {
                        val manifest = withContext(Dispatchers.IO) { fetchAppUpdateManifest(urlText) }
                        _updateState.value = if (isNewerVersion(manifest, currentVersionCode)) {
                            UpdateCheckState.Available(manifest)
                        } else {
                            UpdateCheckState.UpToDate(manifest.versionName)
                        }
                        return@launch
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Exception) {
                        lastError = error.message
                    }
                }
                _updateState.value = UpdateCheckState.Failed(
                    lastError?.takeIf { it.isNotBlank() }
                        ?: "Could not check for updates. Check your internet connection.",
                )
            } finally {
                updateJobActive = false
            }
        }
    }

    // ---------------------------------------------------- PC agent software

    private val _softwareBusy = MutableStateFlow(false)
    val softwareBusy: StateFlow<Boolean> = _softwareBusy.asStateFlow()

    private val _softwareNotice = MutableStateFlow<String?>(null)
    val softwareNotice: StateFlow<String?> = _softwareNotice.asStateFlow()

    private val _softwareError = MutableStateFlow<String?>(null)
    val softwareError: StateFlow<String?> = _softwareError.asStateFlow()

    private val _shareFilePath = MutableStateFlow<String?>(null)
    val shareFilePath: StateFlow<String?> = _shareFilePath.asStateFlow()

    private val _shareRequest = MutableStateFlow(0)
    val shareRequest: StateFlow<Int> = _shareRequest.asStateFlow()

    /** Paired PC agent ki chalti hui exe phone ke Downloads/DocStudio me save karta hai. */
    fun downloadAgentSoftware() {
        if (_softwareBusy.value) return
        viewModelScope.launch {
            _softwareBusy.value = true
            _softwareError.value = null
            _softwareNotice.value = null
            try {
                val agent = settingsRepository.agentSettings.first()
                if (!agent.isPaired) throw IllegalStateException("Pehle PC agent ko pair karo (Shop setup).")
                val (bytes, name) = fetchAgentBytes(agent)
                val where = withContext(Dispatchers.IO) { saveAgentToDownloads(bytes, name) }
                _softwareNotice.value = "PC agent download ho gaya: $where"
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _softwareError.value = error.message ?: "PC agent download nahi ho paya."
            } finally {
                _softwareBusy.value = false
            }
        }
    }

    /** Agent exe download karke share sheet ke liye ready karta hai. */
    fun shareAgentSoftware() {
        if (_softwareBusy.value) return
        viewModelScope.launch {
            _softwareBusy.value = true
            _softwareError.value = null
            _softwareNotice.value = null
            try {
                val agent = settingsRepository.agentSettings.first()
                if (!agent.isPaired) throw IllegalStateException("Pehle PC agent ko pair karo (Shop setup).")
                val (bytes, name) = fetchAgentBytes(agent)
                val file = withContext(Dispatchers.IO) { writeAgentCache(bytes, name) }
                _shareFilePath.value = file.absolutePath
                _shareRequest.value += 1
                _softwareNotice.value = "PC agent file ready hai — share sheet khul raha hai."
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                _softwareError.value = error.message ?: "PC agent share ke liye ready nahi ho paya."
            } finally {
                _softwareBusy.value = false
            }
        }
    }

    private suspend fun fetchAgentBytes(agent: AgentSettings): Pair<ByteArray, String> {
        val port = agent.port.takeIf { it > 0 } ?: AgentProtocol.DEFAULT_PORT
        val client = HttpAgentClient(AgentEndpoint(agent.host, port, agent.token))
        val info = runCatching { withContext(Dispatchers.IO) { client.software() } }.getOrNull()
        val bytes = withContext(Dispatchers.IO) { client.downloadSoftware() }
        if (bytes.isEmpty()) throw IllegalStateException("Agent se khaali file mili.")
        val name = info?.fileName?.trim().orEmpty().substringAfterLast('/').substringAfterLast('\\')
        return bytes to name.ifBlank { "docstudio-agent.exe" }
    }

    private fun saveAgentToDownloads(bytes: ByteArray, name: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DocStudio")
            }
            val uri = appContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Downloads folder me file nahi ban payi.")
            appContext.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Download file likh nahi paye.")
            return "Downloads/DocStudio/$name"
        }
        val dir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.cacheDir, "DocStudio")
            .apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file.absolutePath
    }

    private fun writeAgentCache(bytes: ByteArray, name: String): File {
        val dir = File(appContext.cacheDir, "shared-agent").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        return file
    }

    private var updateJobActive = false

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
