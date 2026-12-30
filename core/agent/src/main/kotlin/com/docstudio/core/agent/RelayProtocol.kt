package com.docstudio.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

/**
 * Wire constants and models shared with the DocStudio cloud relay
 * (`relay/src/protocol.js`). Protocol revision 1 is spoken by relay 0.1.x.
 *
 * The app uses the shop's **intake code** (printed on the shop's QR link) to
 * upload PDFs and a per-job **receipt token** to follow or cancel them. The
 * agent token never reaches the phone.
 */
object RelayProtocol {
    const val VERSION = 1
    const val SERVICE = "docstudio-relay"
    const val PING_PATH = "/api/v1/ping"
    const val MAX_COPIES = 99
    const val DEFAULT_MAX_PDF_BYTES = 25L * 1024 * 1024
    const val DEFAULT_RETENTION_HOURS = 24.0
    const val SOURCE = "mobile"

    const val HEADER_INTAKE_CODE = "X-Intake-Code"
    const val HEADER_IDEMPOTENCY = "X-Idempotency-Key"
    const val HEADER_FILE_NAME = "X-File-Name"

    val PAPERS: List<String> = listOf("A3", "A4", "A5", "Letter", "Legal", "Custom")

    /** Tolerant JSON parser: newer relays may add fields the app does not know yet. */
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    /** Percent-encodes a query value (spaces become %20, never '+'). */
    fun encode(value: String): String = AgentProtocol.encode(value)

    /** Path of the intake validation endpoint (checks the shop code without uploading). */
    fun intakePath(shopId: String, code: String): String =
        "/api/v1/shops/${encode(shopId)}/intake?code=${encode(code)}"

    /** Path + query of the raw-PDF upload endpoint. */
    fun jobsPath(shopId: String, code: String, request: AgentPrintRequest): String {
        val parts = ArrayList<String>(9)
        fun add(key: String, value: String) { parts += "$key=${encode(value)}" }
        add("code", code)
        add("title", request.title)
        add("copies", request.copies.coerceIn(1, MAX_COPIES).toString())
        add("color", request.color.toString())
        add("duplex", request.duplex.toString())
        add("paper", request.paper.ifBlank { "A4" })
        add("filename", request.fileName)
        add("source", SOURCE)
        return "/api/v1/shops/${encode(shopId)}/jobs?" + parts.joinToString("&")
    }

    /** Path of the customer job status endpoint (authenticated by the receipt token). */
    fun jobPath(shopId: String, jobId: String, receiptToken: String): String =
        "/api/v1/shops/${encode(shopId)}/jobs/${encode(jobId)}?receipt=${encode(receiptToken)}"

    /** Path of the cancel endpoint (authenticated by the receipt token). */
    fun cancelPath(shopId: String, jobId: String, receiptToken: String): String =
        "/api/v1/shops/${encode(shopId)}/jobs/${encode(jobId)}/cancel?receipt=${encode(receiptToken)}"

    /** A fresh idempotency key for one composed upload (retried on network errors). */
    fun newIdempotencyKey(): String = UUID.randomUUID().toString()
}

/** Response of `GET /api/v1/ping` on the relay (no authentication). */
@Serializable
data class RelayPing(
    val service: String = "",
    val version: String = "",
    val protocol: Int = RelayProtocol.VERSION,
    val retentionHours: Double = RelayProtocol.DEFAULT_RETENTION_HOURS,
    val authRequired: Boolean = false,
) {
    val isCompatible: Boolean
        get() = service == RelayProtocol.SERVICE && protocol == RelayProtocol.VERSION
}

/** Shop identity returned by the relay. */
@Serializable
data class RelayShopRef(
    val id: String = "",
    val name: String = "",
)

/** Limits reported by the relay intake endpoint. */
@Serializable
data class RelayLimits(
    val maxBytes: Long = RelayProtocol.DEFAULT_MAX_PDF_BYTES,
    val formats: List<String> = emptyList(),
    val retentionHours: Double = RelayProtocol.DEFAULT_RETENTION_HOURS,
)

/** Response of `GET /api/v1/shops/:id/intake?code=...`. */
@Serializable
data class RelayIntakeEnvelope(
    val shop: RelayShopRef = RelayShopRef(),
    val limits: RelayLimits = RelayLimits(),
    val papers: List<String> = emptyList(),
)

/** Lifecycle states of a relay print job. */
object RelayJobStatus {
    const val QUEUED = "queued"
    const val PRINTING = "printing"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    const val EXPIRED = "expired"

    val TERMINAL: Set<String> = setOf(DONE, FAILED, CANCELLED, EXPIRED)
}

/** Public view of a relay job (same shape as `publicJob` in `relay/src/protocol.js`). */
@Serializable
data class RelayJob(
    val id: String = "",
    val shopId: String = "",
    val title: String = "",
    val fileName: String = "",
    val bytes: Long = 0,
    val sha256: String = "",
    val copies: Int = 1,
    val color: Boolean = true,
    val duplex: Boolean = false,
    val paper: String = "A4",
    val status: String = RelayJobStatus.QUEUED,
    val error: String = "",
    val source: String = "",
    val attempts: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val expiresAt: Long = 0,
) {
    val isTerminal: Boolean get() = status in RelayJobStatus.TERMINAL
    val isActive: Boolean
        get() = status == RelayJobStatus.QUEUED || status == RelayJobStatus.PRINTING
    val canCancel: Boolean get() = status == RelayJobStatus.QUEUED

    val statusLabel: String
        get() = when (status) {
            RelayJobStatus.QUEUED -> "In queue at shop"
            RelayJobStatus.PRINTING -> "Printing at shop…"
            RelayJobStatus.DONE -> "Printed — collect at counter"
            RelayJobStatus.FAILED -> "Print failed"
            RelayJobStatus.CANCELLED -> "Cancelled"
            RelayJobStatus.EXPIRED -> "Expired"
            else -> status
        }
}

/** Response of the upload and status endpoints. */
@Serializable
data class RelayJobEnvelope(
    val job: RelayJob? = null,
    val receiptToken: String = "",
    val deduplicated: Boolean = false,
    val reason: String = "",
    val serverTime: Long = 0,
)

/** Response body of a rejected cancel (HTTP 409) with the current job. */
@Serializable
data class RelayCancelEnvelope(
    val error: String = "",
    val job: RelayJob? = null,
)

@Serializable
data class RelayErrorBody(val error: String = "")

/** Result of asking the relay to cancel a job. */
data class RelayCancelResult(
    val job: RelayJob,
    val cancelled: Boolean,
    val message: String = "",
)

/** Parsed relay pairing: relay origin + shop id + intake code. */
data class RelayPairing(
    val baseUrl: String,
    val shopId: String,
    val intakeCode: String,
)

/** Parsing and validation helpers for relay URLs, shop ids and intake codes. */
object RelayAddress {
    private val SHOP_ID = Regex("^[a-f0-9]{8,32}$")
    private val INTAKE_CODE = Regex("^[A-Z2-9]{6,12}$")
    private val INTAKE_PATH = Regex("^/i/([a-f0-9]{8,32})/?$")

    /** Accepts `https://relay.example.com`, `http://host:8787/`, etc. Returns the origin or null. */
    fun normalizeBaseUrl(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        return try {
            val uri = URI(text)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase() ?: return null
            if (host.isBlank()) return null
            val port = if (uri.port in 1..65535) ":${uri.port}" else ""
            "$scheme://$host$port"
        } catch (_: Exception) {
            null
        }
    }

    /** Validates and normalises a relay shop id (8–32 lowercase hex characters). */
    fun normalizeShopId(input: String): String? =
        input.trim().lowercase().takeIf { SHOP_ID.matches(it) }

    /** Validates and normalises a shop intake code (upper case, no 0/O/1/I/L). */
    fun normalizeIntakeCode(input: String): String? =
        input.trim().uppercase().takeIf { INTAKE_CODE.matches(it) }

    /**
     * Parses a shop intake link such as `https://relay.example.com/i/<shopId>?c=<code>`
     * (the link encoded in the shop's QR poster). Returns null when it is not one.
     */
    fun parseIntakeLink(input: String): RelayPairing? {
        val text = input.trim()
        if (text.isEmpty()) return null
        return try {
            val uri = URI(text)
            val base = normalizeBaseUrl(text) ?: return null
            val match = INTAKE_PATH.matchEntire(uri.path.orEmpty()) ?: return null
            val shopId = match.groupValues[1].lowercase()
            val params = parseQuery(uri.rawQuery.orEmpty())
            val code = normalizeIntakeCode(params["c"] ?: params["code"].orEmpty()) ?: return null
            RelayPairing(baseUrl = base, shopId = shopId, intakeCode = code)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) pair.substring(0, eq) else pair
            val value = if (eq >= 0) pair.substring(eq + 1) else ""
            val decodedKey = URLDecoder.decode(key, "UTF-8")
            val decodedValue = URLDecoder.decode(value, "UTF-8")
            if (decodedKey.isNotEmpty()) result[decodedKey] = decodedValue
        }
        return result
    }
}

/** The relay could not be reached at all (no internet, DNS failure, timeout). */
class RelayUnreachableException(
    val baseUrl: String,
    cause: Throwable,
) : AgentException(
    "Could not reach the DocStudio relay at $baseUrl. Check your internet connection and try again.",
    cause,
)

/** The relay answered with an HTTP error status. */
class RelayHttpException(
    val status: Int,
    val serverMessage: String,
    message: String,
) : AgentException(message)

/** The relay sent a response the app could not understand. */
class RelayProtocolException(message: String, cause: Throwable? = null) : AgentException(message, cause)

internal fun friendlyRelayMessage(status: Int, serverMessage: String): String {
    val fallback = serverMessage.trim()
    return when (status) {
        400 -> fallback.ifBlank { "The relay rejected this print job." }
        401 -> "This device is not authorised for the relay. Pair the shop again."
        403 -> fallback.ifBlank { "The shop intake code is wrong or has expired. Pair the shop again with a fresh QR link." }
        404 -> "This shop or print job was not found on the relay. It may have expired after 24 hours."
        409 -> fallback.ifBlank { "The document is already printing at the shop." }
        413 -> "This PDF is larger than the relay's upload limit."
        429 -> fallback.ifBlank { "The shop's print queue is full. Try again in a few minutes." }
        503 -> fallback.ifBlank { "The relay is busy. Try again in a moment." }
        in 300..399 -> "The relay URL redirected. Check the relay address and pair again."
        else -> fallback.ifBlank { "Relay error (HTTP $status)." }
    }
}
