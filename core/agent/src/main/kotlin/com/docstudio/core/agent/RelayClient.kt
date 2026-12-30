package com.docstudio.core.agent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Client for the DocStudio cloud relay's customer (PWA/mobile) API. */
interface RelayClient {
    val baseUrl: String
    val shopId: String

    /** Relay identity and protocol check. Does not need any code. */
    suspend fun ping(): RelayPing

    /** Validates the shop intake code and returns the shop name and upload limits. */
    suspend fun intake(code: String): RelayIntakeEnvelope

    /**
     * Uploads a raw PDF with print options. [idempotencyKey] must stay the same
     * when retrying one composed submission, so a lost response never creates a
     * second job; use a fresh key for a reprint.
     */
    suspend fun submitJob(
        request: AgentPrintRequest,
        pdf: ByteArray,
        intakeCode: String,
        idempotencyKey: String,
    ): RelayJobEnvelope

    /** Fetches the latest job status using the per-job receipt token. */
    suspend fun job(id: String, receiptToken: String): RelayJob

    /**
     * Asks the relay to cancel a queued job. An HTTP 409 (already printing or
     * finished) is returned as [RelayCancelResult.cancelled] = false together
     * with the current job instead of throwing.
     */
    suspend fun cancelJob(id: String, receiptToken: String): RelayCancelResult
}

/**
 * [RelayClient] backed by JDK [HttpURLConnection]. Works on Android API 26+ and
 * on the desktop JVM (used by unit tests against a local HTTP server).
 */
class HttpRelayClient(
    baseUrl: String,
    shopId: String,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val uploadTimeoutMs: Int = UPLOAD_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RelayClient {

    override val baseUrl: String = RelayAddress.normalizeBaseUrl(baseUrl) ?: baseUrl.trim().trimEnd('/')
    override val shopId: String = shopId.trim()

    override suspend fun ping(): RelayPing {
        val response = execute("GET", RelayProtocol.PING_PATH)
        ensureSuccess(response)
        return decode(response.bytes, RelayPing.serializer())
    }

    override suspend fun intake(code: String): RelayIntakeEnvelope {
        val response = execute("GET", RelayProtocol.intakePath(shopId, code.trim().uppercase()))
        ensureSuccess(response)
        return decode(response.bytes, RelayIntakeEnvelope.serializer())
    }

    override suspend fun submitJob(
        request: AgentPrintRequest,
        pdf: ByteArray,
        intakeCode: String,
        idempotencyKey: String,
    ): RelayJobEnvelope {
        if (pdf.isEmpty()) throw RelayProtocolException("The PDF is empty.")
        val code = intakeCode.trim().uppercase()
        val response = execute(
            method = "POST",
            path = RelayProtocol.jobsPath(shopId, code, request),
            body = pdf,
            headers = mapOf(
                "Content-Type" to "application/pdf",
                RelayProtocol.HEADER_INTAKE_CODE to code,
                RelayProtocol.HEADER_IDEMPOTENCY to idempotencyKey,
                RelayProtocol.HEADER_FILE_NAME to RelayProtocol.encode(request.fileName),
            ),
            readTimeoutMs = uploadTimeoutMs,
        )
        ensureSuccess(response)
        val envelope = decode(response.bytes, RelayJobEnvelope.serializer())
        if (envelope.job == null) throw RelayProtocolException("The relay did not return the created print job.")
        if (envelope.receiptToken.isBlank()) {
            throw RelayProtocolException("The relay did not return a receipt for this print job.")
        }
        return envelope
    }

    override suspend fun job(id: String, receiptToken: String): RelayJob {
        val response = execute("GET", RelayProtocol.jobPath(shopId, id, receiptToken))
        ensureSuccess(response)
        val envelope = decode(response.bytes, RelayJobEnvelope.serializer())
        return envelope.job ?: throw RelayProtocolException("The relay returned an empty print job.")
    }

    override suspend fun cancelJob(id: String, receiptToken: String): RelayCancelResult {
        val response = execute(
            method = "POST",
            path = RelayProtocol.cancelPath(shopId, id, receiptToken),
            body = ByteArray(0),
        )
        if (response.status == 200) {
            val job = decode(response.bytes, RelayJobEnvelope.serializer()).job
                ?: throw RelayProtocolException("The relay returned an empty print job.")
            return RelayCancelResult(job = job, cancelled = true)
        }
        if (response.status == 409) {
            val envelope = try {
                RelayProtocol.json.decodeFromString(RelayCancelEnvelope.serializer(), response.bytes.decodeToString())
            } catch (_: Exception) {
                null
            }
            val message = friendlyRelayMessage(409, envelope?.error?.ifBlank { parseError(response.bytes) }.orEmpty())
            val job = envelope?.job
            if (job != null) return RelayCancelResult(job = job, cancelled = false, message = message)
            throw RelayHttpException(409, envelope?.error.orEmpty(), message)
        }
        ensureSuccess(response)
        throw RelayProtocolException("Unexpected response from the relay.")
    }

    private class RawResponse(val status: Int, val bytes: ByteArray)

    private suspend fun execute(
        method: String,
        path: String,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = this.readTimeoutMs,
    ): RawResponse = withContext(ioDispatcher) {
        val url = try {
            URL(baseUrl + path)
        } catch (error: Exception) {
            throw RelayProtocolException("The relay address is not valid.", error)
        }
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (error: IOException) {
            throw RelayUnreachableException(baseUrl, error)
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "DocStudio-Android")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                try {
                    connection.outputStream.use { output -> output.write(body) }
                } catch (error: IOException) {
                    throw RelayUnreachableException(baseUrl, error)
                }
            }
            val status = try {
                connection.responseCode
            } catch (error: IOException) {
                throw RelayUnreachableException(baseUrl, error)
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBytes = try {
                stream?.use { it.readBytes() } ?: ByteArray(0)
            } catch (error: IOException) {
                if (status in 200..299) throw RelayUnreachableException(baseUrl, error)
                ByteArray(0)
            }
            RawResponse(status, responseBytes)
        } finally {
            connection.disconnect()
        }
    }

    private fun ensureSuccess(response: RawResponse) {
        if (response.status in 200..299) return
        val serverMessage = parseError(response.bytes)
        throw RelayHttpException(
            status = response.status,
            serverMessage = serverMessage,
            message = friendlyRelayMessage(response.status, serverMessage),
        )
    }

    private fun parseError(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return try {
            RelayProtocol.json.decodeFromString(RelayErrorBody.serializer(), bytes.decodeToString()).error
        } catch (_: Exception) {
            ""
        }
    }

    private fun <T> decode(bytes: ByteArray, serializer: KSerializer<T>): T {
        if (bytes.isEmpty()) throw RelayProtocolException("The relay sent an empty response.")
        return try {
            RelayProtocol.json.decodeFromString(serializer, bytes.decodeToString())
        } catch (error: Exception) {
            throw RelayProtocolException("Unexpected response from the relay.", error)
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        const val UPLOAD_TIMEOUT_MS = 120_000
    }
}
