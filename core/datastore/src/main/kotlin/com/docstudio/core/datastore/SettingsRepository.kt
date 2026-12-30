package com.docstudio.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

interface SettingsRepository {
    val appPreferences: Flow<AppPreferences>
    val shopProfile: Flow<ShopProfile>
    val agentSettings: Flow<AgentSettings>
    val relaySettings: Flow<RelaySettings>
    val ippPrinterUri: Flow<String>
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setConnectionMode(mode: ConnectionMode)
    suspend fun savePrintDefaults(defaults: PrintDefaults)
    suspend fun setSetupCompleted(completed: Boolean)
    suspend fun saveShopProfile(profile: ShopProfile)
    suspend fun saveAgentSettings(settings: AgentSettings)
    suspend fun saveRelaySettings(settings: RelaySettings)
    suspend fun saveIppPrinterUri(uri: String)
}

@Singleton
class DataStoreSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    private val safeData: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    override val appPreferences: Flow<AppPreferences> = safeData.map { prefs ->
        AppPreferences(
            themeMode = prefs[Keys.THEME_MODE]
                ?.let { stored -> ThemeMode.entries.firstOrNull { it.name == stored } }
                ?: ThemeMode.SYSTEM,
            connectionMode = prefs[Keys.CONNECTION_MODE]
                ?.let { stored -> ConnectionMode.entries.firstOrNull { it.name == stored } }
                ?: ConnectionMode.OFFLINE,
            printDefaults = PrintDefaults(
                copies = (prefs[Keys.PRINT_COPIES] ?: 1).coerceIn(1, PrintDefaults.MAX_COPIES),
                color = prefs[Keys.PRINT_COLOR] ?: true,
                duplex = prefs[Keys.PRINT_DUPLEX] ?: false,
                dpi = prefs[Keys.PRINT_DPI]?.takeIf { it in PrintDefaults.DPI_OPTIONS }
                    ?: PrintDefaults.DEFAULT_DPI,
            ),
            setupCompleted = prefs[Keys.SETUP_COMPLETED] ?: false,
        )
    }

    override val shopProfile: Flow<ShopProfile> = safeData.map { prefs ->
        ShopProfile(
            shopName = prefs[Keys.SHOP_NAME].orEmpty(),
            ownerName = prefs[Keys.OWNER_NAME].orEmpty(),
            phone = prefs[Keys.PHONE].orEmpty(),
            address = prefs[Keys.ADDRESS].orEmpty(),
            footerNote = prefs[Keys.FOOTER_NOTE].orEmpty(),
        )
    }

    override val agentSettings: Flow<AgentSettings> = safeData.map { prefs ->
        AgentSettings(
            host = prefs[Keys.AGENT_HOST].orEmpty(),
            port = prefs[Keys.AGENT_PORT]?.takeIf { it in 1..65535 } ?: DEFAULT_AGENT_PORT,
            token = prefs[Keys.AGENT_TOKEN].orEmpty(),
            agentName = prefs[Keys.AGENT_NAME].orEmpty(),
            printer = prefs[Keys.AGENT_PRINTER].orEmpty(),
        )
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setConnectionMode(mode: ConnectionMode) {
        dataStore.edit { prefs -> prefs[Keys.CONNECTION_MODE] = mode.name }
    }

    override suspend fun savePrintDefaults(defaults: PrintDefaults) {
        val clean = defaults.normalized()
        dataStore.edit { prefs ->
            prefs[Keys.PRINT_COPIES] = clean.copies
            prefs[Keys.PRINT_COLOR] = clean.color
            prefs[Keys.PRINT_DUPLEX] = clean.duplex
            prefs[Keys.PRINT_DPI] = clean.dpi
        }
    }

    override suspend fun setSetupCompleted(completed: Boolean) {
        dataStore.edit { prefs -> prefs[Keys.SETUP_COMPLETED] = completed }
    }

    override suspend fun saveAgentSettings(settings: AgentSettings) {
        dataStore.edit { prefs ->
            prefs[Keys.AGENT_HOST] = settings.host.trim()
            prefs[Keys.AGENT_PORT] = settings.port.takeIf { it in 1..65535 } ?: DEFAULT_AGENT_PORT
            prefs[Keys.AGENT_TOKEN] = settings.token.trim()
            prefs[Keys.AGENT_NAME] = settings.agentName.trim()
            prefs[Keys.AGENT_PRINTER] = settings.printer.trim()
        }
    }

    override val relaySettings: Flow<RelaySettings> = safeData.map { prefs ->
        RelaySettings(
            baseUrl = prefs[Keys.RELAY_URL].orEmpty(),
            shopId = prefs[Keys.RELAY_SHOP_ID].orEmpty(),
            intakeCode = prefs[Keys.RELAY_INTAKE_CODE].orEmpty(),
            shopName = prefs[Keys.RELAY_SHOP_NAME].orEmpty(),
            lastJobId = prefs[Keys.RELAY_LAST_JOB_ID].orEmpty(),
            lastReceiptToken = prefs[Keys.RELAY_LAST_RECEIPT].orEmpty(),
            lastJobTitle = prefs[Keys.RELAY_LAST_TITLE].orEmpty(),
        )
    }

    override val ippPrinterUri: Flow<String> = safeData.map { prefs ->
        prefs[Keys.IPP_PRINTER_URI].orEmpty()
    }

    override suspend fun saveRelaySettings(settings: RelaySettings) {
        dataStore.edit { prefs ->
            prefs[Keys.RELAY_URL] = settings.baseUrl.trim().trimEnd('/')
            prefs[Keys.RELAY_SHOP_ID] = settings.shopId.trim().lowercase()
            prefs[Keys.RELAY_INTAKE_CODE] = settings.intakeCode.trim().uppercase()
            prefs[Keys.RELAY_SHOP_NAME] = settings.shopName.trim()
            prefs[Keys.RELAY_LAST_JOB_ID] = settings.lastJobId.trim()
            prefs[Keys.RELAY_LAST_RECEIPT] = settings.lastReceiptToken.trim()
            prefs[Keys.RELAY_LAST_TITLE] = settings.lastJobTitle.trim()
        }
    }

    override suspend fun saveIppPrinterUri(uri: String) {
        dataStore.edit { prefs -> prefs[Keys.IPP_PRINTER_URI] = uri.trim() }
    }

    override suspend fun saveShopProfile(profile: ShopProfile) {
        dataStore.edit { prefs ->
            prefs[Keys.SHOP_NAME] = profile.shopName.trim()
            prefs[Keys.OWNER_NAME] = profile.ownerName.trim()
            prefs[Keys.PHONE] = profile.phone.trim()
            prefs[Keys.ADDRESS] = profile.address.trim()
            prefs[Keys.FOOTER_NOTE] = profile.footerNote.trim()
        }
    }

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val PRINT_COPIES = intPreferencesKey("print_copies")
        val PRINT_COLOR = booleanPreferencesKey("print_color")
        val PRINT_DUPLEX = booleanPreferencesKey("print_duplex")
        val PRINT_DPI = intPreferencesKey("print_dpi")
        val SETUP_COMPLETED = booleanPreferencesKey("setup_completed")
        val SHOP_NAME = stringPreferencesKey("shop_name")
        val OWNER_NAME = stringPreferencesKey("shop_owner_name")
        val PHONE = stringPreferencesKey("shop_phone")
        val ADDRESS = stringPreferencesKey("shop_address")
        val FOOTER_NOTE = stringPreferencesKey("shop_footer_note")
        val AGENT_HOST = stringPreferencesKey("agent_host")
        val AGENT_PORT = intPreferencesKey("agent_port")
        val AGENT_TOKEN = stringPreferencesKey("agent_token")
        val AGENT_NAME = stringPreferencesKey("agent_name")
        val AGENT_PRINTER = stringPreferencesKey("agent_printer")
        val RELAY_URL = stringPreferencesKey("relay_url")
        val RELAY_SHOP_ID = stringPreferencesKey("relay_shop_id")
        val RELAY_INTAKE_CODE = stringPreferencesKey("relay_intake_code")
        val RELAY_SHOP_NAME = stringPreferencesKey("relay_shop_name")
        val RELAY_LAST_JOB_ID = stringPreferencesKey("relay_last_job_id")
        val RELAY_LAST_RECEIPT = stringPreferencesKey("relay_last_receipt")
        val RELAY_LAST_TITLE = stringPreferencesKey("relay_last_title")
        val IPP_PRINTER_URI = stringPreferencesKey("ipp_printer_uri")
    }

    private companion object {
        const val DEFAULT_AGENT_PORT = 47820
    }
}
