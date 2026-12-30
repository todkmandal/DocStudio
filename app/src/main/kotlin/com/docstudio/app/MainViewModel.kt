package com.docstudio.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docstudio.core.datastore.AppPreferences
import com.docstudio.core.datastore.SettingsRepository
import com.docstudio.core.datastore.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    /**
     * Saved app preferences, or `null` until they have been read once. The app
     * uses [AppPreferences.setupCompleted] to show the one-time shop setup
     * wizard before the main tabs on first launch.
     */
    val appPreferences: StateFlow<AppPreferences?> = settingsRepository.appPreferences
        .map<AppPreferences, AppPreferences?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** `null` until the saved preference has been read, so the system theme applies. */
    val themeMode: StateFlow<ThemeMode?> = settingsRepository.appPreferences
        .map<AppPreferences, ThemeMode?> { it.themeMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Lets the user dismiss the one-time wizard with "Later"; it stays available in Settings. */
    fun markSetupComplete() {
        viewModelScope.launch {
            settingsRepository.setSetupCompleted(true)
        }
    }
}
