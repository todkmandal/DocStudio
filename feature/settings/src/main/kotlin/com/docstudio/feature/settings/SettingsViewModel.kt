package com.docstudio.feature.settings

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
)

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

    private var updateJobActive = false

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
