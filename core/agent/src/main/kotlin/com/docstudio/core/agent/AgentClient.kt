package com.docstudio.core.agent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Result of converting an Office document to PDF on the PC agent. */
data class AgentConvertedPdf(
    val fileName: String,
    val bytes: ByteArray,
)

/** Client for the DocStudio PC agent HTTP API (protocol v1). */
interface AgentClient {
    val endpoint: AgentEndpoint

    /** Fetches agent identity. Does not need a pairing token. */
    suspend fun ping(): AgentPing

    /** Lists printers installed on the PC. Requires a valid token. */
    suspend fun printers(): AgentPrintersResponse

    /** Uploads a PDF and queues it for printing. Requires a valid token. */
    suspend fun submitJob(request: AgentPrintRequest, pdf: ByteArray): AgentJob

    /** Lists jobs on the PC, newest first. */
    suspend fun jobs(): List<AgentJob>

    /** Fetches the latest status of one job. */
    suspend fun job(id: String): AgentJob

    /** Deletes a queued or finished job. Throws 409 [AgentHttpException] while printing. */
    suspend fun deleteJob(id: String): Boolean

    /** Converts an Office document to PDF using the PC agent (LibreOffice). */
    suspend fun convertOfficeToPdf(fileName: String, bytes: ByteArray): AgentConvertedPdf

    /** Lists the shop's Received files (QR intake inbox) via the PC agent's relay pairing. */
    suspend fun inbox(): AgentInboxEnvelope

    /** Downloads one Received file's original bytes. */
    suspend fun inboxFile(id: String): ByteArray

    /** Removes one Received file from the relay inbox. */
    suspend fun deleteInboxItem(id: String): Boolean

    /** Saves the shop default printer (wired/Wi-Fi) on the PC agent. Returns the saved name. */
    suspend fun setDefaultPrinter(name: String): String

    /** Fetches details of the PC agent software running on the PC. */
    suspend fun software(): AgentSoftwareInfo

    /** Enables auto-start for the PC agent and optionally saves [defaultPrinter]. */
    suspend fun installSoftware(defaultPrinter: String): AgentSoftwareInstallResult

    /** Downloads the PC agent executable so it can be shared with another PC. */
    suspend fun downloadSoftware(): ByteArray
}

/**
 * [AgentClient] backed by JDK [HttpURLConnection]. Works on Android API 26+
 * and on the desktop JVM (used by unit tests against a local HTTP server).
 */
class HttpAgentClient(
    override val endpoint: AgentEndpoint,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val submitTimeoutMs: Int = SUBMIT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AgentClient {

    override suspend fun ping(): AgentPing =
        decode(request("GET", AgentProtocol.PING_PATH, authorized = false), AgentPing.serializer())

    override suspend fun printers(): AgentPrintersResponse =
        decode(request("GET", AgentProtocol.PRINTERS_PATH), AgentPrintersResponse.serializer())

    override suspend fun submitJob(request: AgentPrintRequest, pdf: ByteArray): AgentJob {
        if (pdf.isEmpty()) throw AgentProtocolException("The PDF is empty.")
        if (pdf.size > AgentProtocol.MAX_PDF_BYTES) {
            throw AgentProtocolException("This PDF is larger than the PC agent's 100 MB limit.")
        }
        val path = AgentProtocol.JOBS_PATH + "?" + AgentProtocol.jobsQuery(request)
        val body = request(
            method = "POST",
            path = path,
            body = pdf,
            contentType = "application/pdf",
            readTimeoutMs = submitTimeoutMs,
        )
        val envelope = decode(body, AgentJobEnvelope.serializer())
        return envelope.job ?: throw AgentProtocolException("The PC agent did not return the created job.")
    }

    override suspend fun jobs(): List<AgentJob> =
        decode(request("GET", AgentProtocol.JOBS_PATH), AgentJobsEnvelope.serializer()).jobs

    override suspend fun job(id: String): AgentJob {
        val envelope = decode(request("GET", AgentProtocol.jobPath(id)), AgentJobEnvelope.serializer())
        return envelope.job ?: throw AgentProtocolException("The PC agent returned an empty job.")
    }

    override suspend fun deleteJob(id: String): Boolean {
        request("DELETE", AgentProtocol.jobPath(id))
        return true
    }

    override suspend fun convertOfficeToPdf(fileName: String, bytes: ByteArray): AgentConvertedPdf {
        if (bytes.isEmpty()) throw AgentProtocolException("The document is empty.")
        if (bytes.size.toLong() > AgentProtocol.MAX_CONVERT_BYTES) {
            throw AgentProtocolException("This document is larger than the PC agent's 50 MB conversion limit.")
        }
        val safeName = fileName.ifBlank { "document" }
        val path = AgentProtocol.CONVERT_PATH + "?filename=" + AgentProtocol.encode(safeName)
        val pdf = request(
            method = "POST",
            path = path,
            body = bytes,
            contentType = "application/octet-stream",
            readTimeoutMs = SUBMIT_TIMEOUT_MS,
        )
        if (pdf.isEmpty()) throw AgentProtocolException("The PC agent returned an empty converted PDF.")
        val outName = safeName.substringBeforeLast('.', safeName).ifBlank { "document" } + ".pdf"
        return AgentConvertedPdf(fileName = outName, bytes = pdf)
    }

    override suspend fun inbox(): AgentInboxEnvelope =
        decode(request("GET", AgentProtocol.INBOX_PATH), AgentInboxEnvelope.serializer())

    override suspend fun inboxFile(id: String): ByteArray =
        request("GET", AgentProtocol.inboxFilePath(id), readTimeoutMs = submitTimeoutMs)

    override suspend fun deleteInboxItem(id: String): Boolean {
        request("DELETE", AgentProtocol.inboxItemPath(id))
        return true
    }

    override suspend fun setDefaultPrinter(name: String): String {
        val body = AgentProtocol.json
            .encodeToString(SetDefaultPrinterBody.serializer(), SetDefaultPrinterBody(name))
            .encodeToByteArray()
        val response = request(
            method = "PUT",
            path = AgentProtocol.DEFAULT_PRINTER_PATH,
            body = body,
            contentType = "application/json",
        )
        return decode(response, SetDefaultPrinterResponse.serializer()).saved
    }

    override suspend fun software(): AgentSoftwareInfo {
        val envelope = decode(request("GET", AgentProtocol.SOFTWARE_PATH), AgentSoftwareEnvelope.serializer())
        return envelope.software ?: throw AgentProtocolException("The PC agent did not return software details.")
    }

    override suspend fun installSoftware(defaultPrinter: String): AgentSoftwareInstallResult {
        val body = AgentProtocol.json
            .encodeToString(InstallSoftwareBody.serializer(), InstallSoftwareBody(defaultPrinter))
            .encodeToByteArray()
        return decode(
            request(
                method = "POST",
                path = AgentProtocol.SOFTWARE_INSTALL_PATH,
                body = body,
                contentType = "application/json",
            ),
            AgentSoftwareInstallResult.serializer(),
        )
    }

    override suspend fun downloadSoftware(): ByteArray =
        request("GET", AgentProtocol.SOFTWARE_DOWNLOAD_PATH, readTimeoutMs = submitTimeoutMs)

    private suspend fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        authorized: Boolean = true,
        readTimeoutMs: Int = this.readTimeoutMs,
    ): ByteArray = withContext(ioDispatcher) {
        val url = URL(endpoint.baseUrl + path)
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (error: IOException) {
            throw AgentUnreachableException(endpoint.displayAddress, error)
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "DocStudio-Android")
            if (authorized && endpoint.token.isNotBlank()) {
                connection.setRequestProperty(AgentProtocol.TOKEN_HEADER, endpoint.token)
            }
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                try {
                    connection.outputStream.use { output -> output.write(body) }
                } catch (error: IOException) {
                    throw AgentUnreachableException(endpoint.displayAddress, error)
                }
            }
            val status = try {
                connection.responseCode
            } catch (error: IOException) {
                throw AgentUnreachableException(endpoint.displayAddress, error)
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBytes = try {
                stream?.use { it.readBytes() } ?: ByteArray(0)
            } catch (error: IOException) {
                if (status in 200..299) throw AgentUnreachableException(endpoint.displayAddress, error)
                ByteArray(0)
            }
            if (status !in 200..299) {
                val serverMessage = parseError(responseBytes)
                throw AgentHttpException(status, friendlyHttpMessage(status, serverMessage))
            }
            responseBytes
        } finally {
            connection.disconnect()
        }
    }

    private fun parseError(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return try {
            AgentProtocol.json.decodeFromString(AgentErrorBody.serializer(), bytes.decodeToString()).error
        } catch (_: Exception) {
            ""
        }
    }

    private fun <T> decode(bytes: ByteArray, serializer: KSerializer<T>): T {
        if (bytes.isEmpty()) throw AgentProtocolException("The PC agent sent an empty response.")
        return try {
            AgentProtocol.json.decodeFromString(serializer, bytes.decodeToString())
        } catch (error: Exception) {
            throw AgentProtocolException("Unexpected response from the PC agent.", error)
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 4_000
        const val DEFAULT_READ_TIMEOUT_MS = 20_000
        const val SUBMIT_TIMEOUT_MS = 120_000
    }
}

@Serializable
private data class SetDefaultPrinterBody(val name: String)

@Serializable
private data class SetDefaultPrinterResponse(val default: String = "", val saved: String = "")

@Serializable
private data class InstallSoftwareBody(val printer: String)
