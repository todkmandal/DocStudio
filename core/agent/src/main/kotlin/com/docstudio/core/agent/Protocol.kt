package com.docstudio.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

/**
 * Wire constants shared with the DocStudio PC agent (see `agent/README.md`).
 * Protocol revision 1 is implemented by agent version 0.1.x.
 */
object AgentProtocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 47820
    const val DEFAULT_DISCOVERY_PORT = 47821
    const val DISCOVERY_PROBE = "DOCSTUDIO_DISCOVER_V1"
    const val TOKEN_HEADER = "X-DocStudio-Token"
    const val PING_PATH = "/api/v1/ping"
    const val PRINTERS_PATH = "/api/v1/printers"
    const val DEFAULT_PRINTER_PATH = "/api/v1/printers/default"
    const val JOBS_PATH = "/api/v1/jobs"
    const val CONVERT_PATH = "/api/v1/convert"
    const val INBOX_PATH = "/api/v1/inbox"
    const val SOFTWARE_PATH = "/api/v1/software"
    const val SOFTWARE_DOWNLOAD_PATH = "/api/v1/software/download"
    const val SOFTWARE_INSTALL_PATH = "/api/v1/software/install"
    const val MAX_PDF_BYTES = 100L * 1024 * 1024
    const val MAX_CONVERT_BYTES = 50L * 1024 * 1024
    const val MAX_COPIES = 99

    /** Tolerant JSON parser: newer agents may add fields the app does not know yet. */
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    /** URL path of a single job. */
    fun jobPath(id: String): String = "$JOBS_PATH/${encode(id)}"

    /** URL path of one Received-files inbox item (DELETE). */
    fun inboxItemPath(id: String): String = "$INBOX_PATH/${encode(id)}"

    /** URL path that downloads one Received file's original bytes. */
    fun inboxFilePath(id: String): String = "$INBOX_PATH/${encode(id)}/file"

    /** Percent-encodes a query value (spaces become %20, never '+'). */
    fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Builds the query string for a raw-PDF job upload. */
    fun jobsQuery(request: AgentPrintRequest): String {
        val parts = ArrayList<String>(8)
        fun add(key: String, value: String) { parts += "$key=${encode(value)}" }
        add("title", request.title)
        if (request.printer.isNotBlank()) add("printer", request.printer)
        add("copies", request.copies.coerceIn(1, MAX_COPIES).toString())
        add("duplex", request.duplex.toString())
        add("color", request.color.toString())
        if (request.paper.isNotBlank()) add("paper", request.paper)
        add("filename", request.fileName)
        add("source", request.source)
        return parts.joinToString("&")
    }
}

/** Response of `GET /api/v1/ping` (no token required). */
@Serializable
data class AgentPing(
    val service: String = "",
    val version: String = "",
    val protocol: Int = AgentProtocol.VERSION,
    val name: String = "",
    val platform: String = "",
    val authRequired: Boolean = true,
) {
    val isCompatible: Boolean get() = protocol == AgentProtocol.VERSION
    val platformLabel: String get() = platformLabel(platform)
}

/** Printer installed on the shop computer. */
@Serializable
data class AgentPrinter(
    val name: String = "",
    val isDefault: Boolean = false,
    val status: String = "",
    val driver: String = "",
    val port: String = "",
) {
    val statusLabel: String
        get() = when (status) {
            "idle" -> "Ready"
            "printing" -> "Printing"
            "busy" -> "Busy"
            "offline" -> "Offline"
            "paused" -> "Paused"
            "disabled" -> "Disabled"
            "stopped" -> "Stopped"
            "error" -> "Error"
            "" -> ""
            else -> status.replaceFirstChar { it.uppercase() }
        }
}

/** Response of `GET /api/v1/printers`. */
@Serializable
data class AgentPrintersResponse(
    val printers: List<AgentPrinter> = emptyList(),
    val default: String = "",
    /** Shop default printer saved from the app (wired or Wi-Fi), blank if none. */
    val saved: String = "",
) {
    /** Printer to preselect: the saved shop default, otherwise the OS default. */
    val preferredName: String get() = saved.ifBlank { default }
}

/**
 * One file in the shop's Received files inbox: a photo or PDF uploaded by a
 * customer through the QR intake page. Fetched from the relay by the PC agent.
 */
@Serializable
data class AgentInboxItem(
    val id: String = "",
    val shopId: String = "",
    val title: String = "",
    val fileName: String = "",
    val contentType: String = "",
    val kind: String = "",
    val bytes: Long = 0,
    val sha256: String = "",
    val source: String = "",
    val createdAt: Long = 0,
    val expiresAt: Long = 0,
) {
    val isImage: Boolean get() = kind == "image" || contentType.startsWith("image/")
    val isPdf: Boolean get() = kind == "pdf" || contentType == "application/pdf"
}

/** Response of `GET /api/v1/inbox`. */
@Serializable
data class AgentInboxEnvelope(
    val items: List<AgentInboxItem> = emptyList(),
    /** False when the PC agent has no relay pairing, so the inbox is unavailable. */
    val configured: Boolean = true,
)

/** Details of the PC agent software running on the shop computer. */
@Serializable
data class AgentSoftwareInfo(
    val name: String = "DocStudio PC Agent",
    val version: String = "",
    val platform: String = "",
    val arch: String = "",
    val fileName: String = "docstudio-agent.exe",
    val sizeBytes: Long = 0,
    val sha256: String = "",
    val available: Boolean = false,
    val autostart: Boolean = false,
    val executable: String = "",
)

@Serializable
data class AgentSoftwareEnvelope(val software: AgentSoftwareInfo? = null)

/** Result of installing/enabling auto-start for the PC agent from the app. */
@Serializable
data class AgentSoftwareInstallResult(
    val installed: Boolean = false,
    val autostart: Boolean = false,
    val autostartPath: String = "",
    val message: String = "",
    val defaultPrinter: String = "",
    val software: AgentSoftwareInfo? = null,
)

/** Lifecycle states of a print job reported by the agent. */
object AgentJobStatus {
    const val QUEUED = "queued"
    const val PRINTING = "printing"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"

    val TERMINAL: Set<String> = setOf(DONE, FAILED, CANCELLED)
}

/** A print job stored on the PC agent. */
@Serializable
data class AgentJob(
    val id: String = "",
    val title: String = "",
    val printer: String = "",
    val copies: Int = 1,
    val duplex: Boolean = false,
    val color: Boolean = true,
    val paper: String = "",
    val status: String = AgentJobStatus.QUEUED,
    val error: String = "",
    val source: String = "",
    val fileName: String = "",
    val bytes: Long = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
) {
    val isTerminal: Boolean get() = status in AgentJobStatus.TERMINAL
    val isActive: Boolean get() = status == AgentJobStatus.QUEUED || status == AgentJobStatus.PRINTING

    val statusLabel: String
        get() = when (status) {
            AgentJobStatus.QUEUED -> "Queued on PC"
            AgentJobStatus.PRINTING -> "Printing on PC…"
            AgentJobStatus.DONE -> "Printed"
            AgentJobStatus.FAILED -> "Print failed"
            AgentJobStatus.CANCELLED -> "Cancelled"
            else -> status
        }
}

@Serializable
data class AgentJobEnvelope(val job: AgentJob? = null)

@Serializable
data class AgentJobsEnvelope(val jobs: List<AgentJob> = emptyList())

@Serializable
data class AgentErrorBody(val error: String = "")

/** UDP discovery reply sent by the agent on port 47821. */
@Serializable
data class AgentDiscoveryResponse(
    val service: String = "",
    val protocol: Int = 0,
    val name: String = "",
    val version: String = "",
    val platform: String = "",
    val port: Int = 0,
    val authRequired: Boolean = true,
    val printers: List<String> = emptyList(),
)

/** Parameters for submitting a PDF print job. */
data class AgentPrintRequest(
    val title: String,
    val printer: String = "",
    val copies: Int = 1,
    val duplex: Boolean = false,
    val color: Boolean = true,
    val paper: String = "",
    val fileName: String = "document.pdf",
    val source: String = "mobile",
)

/** Address + pairing token of a PC agent. */
data class AgentEndpoint(
    val host: String,
    val port: Int = AgentProtocol.DEFAULT_PORT,
    val token: String = "",
) {
    val baseUrl: String
        get() {
            val cleaned = host.trim()
            val bracketed = if (cleaned.contains(':') && !cleaned.startsWith("[")) "[$cleaned]" else cleaned
            return "http://$bracketed:$port"
        }

    /** "http://192.168.1.5:47820" for display. */
    val displayAddress: String get() = "$host:$port"
}

/** Parsing helpers for user-entered agent addresses. */
object AgentAddress {

    /**
     * Parses input such as `192.168.1.5`, `192.168.1.5:47820`,
     * `http://192.168.1.5:47820/` or `[fe80::1]:47820`.
     * Returns null when the input is blank or the port is invalid.
     */
    fun parse(input: String, defaultPort: Int = AgentProtocol.DEFAULT_PORT): Pair<String, Int>? {
        var text = input.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        text = when {
            lower.startsWith("http://") -> text.substring(7)
            lower.startsWith("https://") -> text.substring(8)
            else -> text
        }
        val slash = text.indexOf('/')
        if (slash >= 0) text = text.substring(0, slash)
        text = text.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("[")) {
            val end = text.indexOf(']')
            if (end < 0) return null
            val host = text.substring(1, end).trim()
            if (host.isEmpty()) return null
            val rest = text.substring(end + 1)
            val port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(":") -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
            if (port !in 1..65535) return null
            return host to port
        }

        val firstColon = text.indexOf(':')
        val lastColon = text.lastIndexOf(':')
        if (firstColon >= 0 && firstColon == lastColon) {
            val host = text.substring(0, firstColon).trim()
            val port = text.substring(firstColon + 1).trim().toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            return host to port
        }
        if (firstColon >= 0) {
            // Unbracketed IPv6 literal without a port.
            return text to defaultPort
        }
        if (text.any { it.isWhitespace() } || text.contains(']') || text.contains('[')) return null
        return text to defaultPort
    }

    /** Returns just the host part of [input], or blank when it cannot be parsed. */
    fun cleanHost(input: String): String = parse(input)?.first.orEmpty()
}

/** Base type for all agent failures with a user-readable message. */
open class AgentException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The agent could not be reached at all (wrong IP, different Wi-Fi, not running). */
class AgentUnreachableException(
    val address: String,
    cause: Throwable,
) : AgentException(
    "Could not reach the PC agent at $address. Check that the phone and PC are on the same Wi-Fi and the agent is running.",
    cause,
)

/** The agent answered with an HTTP error status. */
class AgentHttpException(
    val status: Int,
    message: String,
) : AgentException(message)

/** The agent sent a response the app could not understand. */
class AgentProtocolException(message: String, cause: Throwable? = null) : AgentException(message, cause)

internal fun friendlyHttpMessage(status: Int, serverMessage: String): String {
    val fallback = serverMessage.trim()
    return when (status) {
        400 -> fallback.ifBlank { "The PC agent rejected the request." }
        401, 403 -> "Pairing token is wrong or missing. Check the token shown on the PC agent window."
        404 -> fallback.ifBlank { "The PC agent could not find that job." }
        409 -> fallback.ifBlank { "The job is printing right now and cannot be cancelled." }
        413 -> fallback.ifBlank { "This file is larger than the PC agent's limit." }
        503 -> fallback.ifBlank { "The PC agent is busy. Try again in a moment." }
        else -> fallback.ifBlank { "PC agent error (HTTP $status)." }
    }
}

internal fun platformLabel(platform: String): String = when (platform.lowercase()) {
    "windows" -> "Windows"
    "linux" -> "Linux"
    "android" -> "Android"
    "" -> "PC"
    else -> platform.replaceFirstChar { it.uppercase() }
}
