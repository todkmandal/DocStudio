package com.docstudio.core.datastore

/** User-selectable app theme. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Where the shop mostly works. OFFLINE uses only the local Wi-Fi / PC agent
 * (and the phone's own print services); ONLINE adds the Cloudflare relay for
 * remote printing and the QR intake page. Both transports stay available, but
 * the selected mode decides which one is shown first across the app.
 */
enum class ConnectionMode { OFFLINE, ONLINE }

/** Editable default print options applied to new print jobs (agent, relay, IPP). */
data class PrintDefaults(
    val copies: Int = 1,
    val color: Boolean = true,
    val duplex: Boolean = false,
    val dpi: Int = 300,
) {
    /** Clamps values into the ranges the PC agent and relay accept. */
    fun normalized(): PrintDefaults = copy(
        copies = copies.coerceIn(1, MAX_COPIES),
        dpi = if (dpi in DPI_OPTIONS) dpi else DEFAULT_DPI,
    )

    companion object {
        const val MAX_COPIES = 99
        const val DEFAULT_DPI = 300
        val DPI_OPTIONS = listOf(150, 300, 600)
    }
}

/** Lightweight app preferences stored in DataStore. */
data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val connectionMode: ConnectionMode = ConnectionMode.OFFLINE,
    val printDefaults: PrintDefaults = PrintDefaults(),
    /** True once the one-time full-system setup wizard has been finished. */
    val setupCompleted: Boolean = false,
)

/**
 * Saved pairing with a DocStudio PC agent on the shop's LAN. Stored only on
 * this device; the token never leaves the phone except to authenticate
 * requests to that PC agent.
 */
data class AgentSettings(
    val host: String = "",
    val port: Int = 47820,
    val token: String = "",
    val agentName: String = "",
    val printer: String = "",
) {
    val isPaired: Boolean get() = host.isNotBlank() && token.isNotBlank()
    val endpointAddress: String get() = "$host:$port"
}

/**
 * Saved pairing with a DocStudio cloud relay shop (Phase 4 QR / remote print).
 * The app only stores the shop's public relay origin, shop id and intake code
 * (the same values encoded in the shop's QR link); the shop's agent token never
 * reaches the phone. The last job receipt is kept so the app can reopen the
 * status of the most recent upload without creating a duplicate job.
 */
data class RelaySettings(
    val baseUrl: String = "",
    val shopId: String = "",
    val intakeCode: String = "",
    val shopName: String = "",
    val lastJobId: String = "",
    val lastReceiptToken: String = "",
    val lastJobTitle: String = "",
) {
    val isPaired: Boolean get() = baseUrl.isNotBlank() && shopId.isNotBlank() && intakeCode.isNotBlank()
    val hasLastJob: Boolean get() = lastJobId.isNotBlank() && lastReceiptToken.isNotBlank()

    /** Customer intake link for this shop, e.g. https://relay.example.com/i/<shopId>?c=<code>. */
    val intakeUrl: String get() = if (isPaired) "$baseUrl/i/$shopId?c=$intakeCode" else ""
}

/**
 * Offline shop profile. Saved only on this device, no account or login needed.
 * Later phases use it on receipts, QR posters and print headers.
 */
data class ShopProfile(
    val shopName: String = "",
    val ownerName: String = "",
    val phone: String = "",
    val address: String = "",
    val footerNote: String = "",
)

/** GitHub and hosted-service links used for updates, agent downloads and docs. */
object DocStudioLinks {
    const val GITHUB_OWNER = "todkmandal"
    const val GITHUB_REPO = "DocStudio"
    const val GITHUB_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    const val RELEASES_URL = "$GITHUB_URL/releases/latest"
    const val AGENT_WINDOWS_DOWNLOAD_URL =
        "$GITHUB_URL/releases/latest/download/docstudio-agent-windows-amd64.exe"
    const val AGENT_LINUX_DOWNLOAD_URL =
        "$GITHUB_URL/releases/latest/download/docstudio-agent-linux-amd64"
    const val UPDATE_MANIFEST_URL =
        "https://raw.githubusercontent.com/$GITHUB_OWNER/$GITHUB_REPO/main/relay/public/app/version.json"
    const val PRIVACY_URL = "$GITHUB_URL/blob/main/PRIVACY.md"
}
