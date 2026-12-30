package com.docstudio.core.print

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import javax.net.ssl.SSLException

/**
 * Minimal IPP 1.1 Print-Job client (Phase 5 direct Wi-Fi printing).
 *
 * Sends a PDF to an IPP endpoint (ipp://, ipps://, http://, https://) using a
 * simple Print-Job operation. This is intentionally small and printer-friendly;
 * unsupported optional attributes are ignored by printers.
 */
class IppPrintClient(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 20_000,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    data class Request(
        val printerUri: String,
        val pdf: ByteArray,
        val jobName: String = "DocStudio document",
        val copies: Int = 1,
        val color: Boolean = true,
        val duplex: Boolean = false,
        val userName: String = "docstudio",
    )

    data class Result(
        val httpStatus: Int,
        val ippStatus: Int,
        val message: String,
    ) {
        val isSuccess: Boolean get() = httpStatus in 200..299 && ippStatus == 0
    }

    suspend fun print(request: Request): Result = withContext(ioDispatcher) {
        val normalized = normalizePrinterUri(request.printerUri)
            ?: throw IppPrintException("Enter a valid IPP printer address, for example ipp://192.168.1.50/ipp/print.")
        if (request.pdf.isEmpty()) throw IppPrintException("The PDF is empty.")
        val payload = buildPrintJobRequest(request, normalized.ippUri)
        val conn = (URL(normalized.httpUrl).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Content-Type", "application/ipp")
            conn.setRequestProperty("Accept", "application/ipp")
            conn.setRequestProperty("User-Agent", "DocStudio-Android")
            conn.setFixedLengthStreamingMode(payload.size)
            try {
                conn.outputStream.use { it.write(payload) }
            } catch (e: SSLException) {
                throw IppPrintException("Secure connection to the printer failed. Try ipp:// (not ipps://) or check the printer certificate.", e)
            } catch (e: IOException) {
                throw IppPrintException("Could not connect to the printer. Check Wi-Fi and the printer address.", e)
            }
            val status = try {
                conn.responseCode
            } catch (e: SSLException) {
                throw IppPrintException("Secure connection to the printer failed. Try ipp:// (not ipps://) or check the printer certificate.", e)
            } catch (e: IOException) {
                throw IppPrintException("Could not connect to the printer. Check Wi-Fi and the printer address.", e)
            }
            val body = try {
                (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            } catch (_: Exception) {
                ByteArray(0)
            }
            val ippStatus = parseIppStatus(body)
            val message = when {
                status !in 200..299 -> "Printer returned HTTP $status."
                ippStatus == null -> "Printer returned an unreadable IPP response."
                ippStatus == 0 -> "Sent to printer."
                else -> "Printer rejected the job (IPP status 0x${ippStatus.toString(16).padStart(4, '0')})."
            }
            Result(status, ippStatus ?: -1, message)
        } finally {
            conn.disconnect()
        }
    }

    data class NormalizedPrinterUri(val httpUrl: String, val ippUri: String)

    fun normalizePrinterUri(input: String): NormalizedPrinterUri? {
        val raw0 = input.trim()
        if (raw0.isEmpty()) return null
        val raw = when {
            "://" in raw0 -> raw0
            raw0.startsWith("//") -> "ipp:$raw0"
            else -> "ipp://$raw0" // allow plain IP/host
        }
        return try {
            val uri = URI(raw)
            val scheme = (uri.scheme ?: return null).lowercase()
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else when (scheme) {
                "ipp", "http" -> 631
                "ipps", "https" -> 443
                else -> return null
            }
            val path = uri.rawPath?.takeIf { it.isNotBlank() && it != "/" } ?: "/ipp/print"
            val httpScheme = when (scheme) {
                "ipp", "http" -> "http"
                "ipps", "https" -> "https"
                else -> return null
            }
            val ippScheme = when (scheme) {
                "ipp", "http" -> "ipp"
                "ipps", "https" -> "ipps"
                else -> return null
            }
            val httpUrl = "$httpScheme://$host:$port$path"
            val ippUri = "$ippScheme://$host:$port$path"
            NormalizedPrinterUri(httpUrl, ippUri)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun checkPrinter(printerUri: String): Result = withContext(ioDispatcher) {
        val normalized = normalizePrinterUri(printerUri)
            ?: throw IppPrintException("Enter a valid IPP printer address, for example ipp://192.168.1.50/ipp/print.")
        val payload = buildGetPrinterAttributesRequest(normalized.ippUri)
        val conn = (URL(normalized.httpUrl).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Content-Type", "application/ipp")
            conn.setRequestProperty("Accept", "application/ipp")
            conn.setRequestProperty("User-Agent", "DocStudio-Android")
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            val body = try {
                (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            } catch (_: Exception) {
                ByteArray(0)
            }
            val ippStatus = parseIppStatus(body)
            val name = parsePrinterName(body) ?: normalized.ippUri
            val message = when {
                status !in 200..299 -> "Printer returned HTTP $status."
                ippStatus == null -> "Printer returned an unreadable IPP response."
                ippStatus == 0 -> "Printer reachable: $name"
                else -> "Printer responded with IPP status 0x${ippStatus.toString(16).padStart(4, '0')}."
            }
            Result(status, ippStatus ?: -1, message)
        } catch (e: IppPrintException) {
            throw e
        } catch (e: SSLException) {
            throw IppPrintException("Secure connection to the printer failed. Try ipp:// (not ipps://) or check the printer certificate.", e)
        } catch (e: IOException) {
            throw IppPrintException("Could not connect to the printer. Check Wi-Fi and the printer address.", e)
        } finally {
            conn.disconnect()
        }
    }

    fun buildGetPrinterAttributesRequest(ippPrinterUri: String): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeByte(0x01); data.writeByte(0x01) // IPP 1.1
        data.writeShort(0x000B) // Get-Printer-Attributes
        data.writeInt(2)
        data.writeByte(0x01) // operation attrs
        writeAttr(data, 0x47, "attributes-charset", "utf-8")
        writeAttr(data, 0x48, "attributes-natural-language", "en")
        writeAttr(data, 0x45, "printer-uri", ippPrinterUri)
        writeAttr(data, 0x44, "requested-attributes", "printer-name")
        data.writeByte(0x03) // end
        data.flush()
        return out.toByteArray()
    }

    fun parsePrinterName(response: ByteArray): String? {
        // Minimal scan for "printer-name" attribute value in response bytes.
        val needle = "printer-name".toByteArray(Charsets.UTF_8)
        val idx = indexOf(response, needle)
        if (idx < 0) return null
        // value length is 2 bytes after name bytes
        val valueLenPos = idx + needle.size
        if (valueLenPos + 2 > response.size) return null
        val len = ((response[valueLenPos].toInt() and 0xff) shl 8) or (response[valueLenPos + 1].toInt() and 0xff)
        val start = valueLenPos + 2
        if (len <= 0 || start + len > response.size) return null
        return response.copyOfRange(start, start + len).toString(Charsets.UTF_8).trim().ifBlank { null }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    fun buildPrintJobRequest(request: Request, ippPrinterUri: String): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        // IPP version 1.1
        data.writeByte(0x01)
        data.writeByte(0x01)
        // operation-id: Print-Job (0x0002)
        data.writeShort(0x0002)
        // request-id
        data.writeInt(1)

        // operation-attributes-tag
        data.writeByte(0x01)
        writeAttr(data, 0x47, "attributes-charset", "utf-8")
        writeAttr(data, 0x48, "attributes-natural-language", "en")
        writeAttr(data, 0x45, "printer-uri", ippPrinterUri)
        writeAttr(data, 0x42, "requesting-user-name", request.userName.ifBlank { "docstudio" })
        writeAttr(data, 0x42, "job-name", request.jobName.ifBlank { "DocStudio document" })
        writeAttr(data, 0x49, "document-format", "application/pdf")

        // job-attributes-tag
        data.writeByte(0x02)
        writeIntegerAttr(data, "copies", request.copies.coerceIn(1, 99))
        val sides = if (request.duplex) "two-sided-long-edge" else "one-sided"
        writeAttr(data, 0x44, "sides", sides) // keyword
        val colorMode = if (request.color) "color" else "monochrome"
        writeAttr(data, 0x44, "print-color-mode", colorMode)

        // end-of-attributes-tag
        data.writeByte(0x03)
        data.write(request.pdf)
        data.flush()
        return out.toByteArray()
    }

    private fun writeAttr(data: DataOutputStream, tag: Int, name: String, value: String) {
        data.writeByte(tag)
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val valueBytes = value.toByteArray(Charsets.UTF_8)
        data.writeShort(nameBytes.size)
        data.write(nameBytes)
        data.writeShort(valueBytes.size)
        data.write(valueBytes)
    }

    private fun writeIntegerAttr(data: DataOutputStream, name: String, value: Int) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        data.writeByte(0x21) // integer
        data.writeShort(nameBytes.size)
        data.write(nameBytes)
        data.writeShort(4)
        data.writeInt(value)
    }

    fun parseIppStatus(response: ByteArray): Int? {
        if (response.size < 8) return null
        // bytes 0-1 version, 2-3 status-code
        return ((response[2].toInt() and 0xff) shl 8) or (response[3].toInt() and 0xff)
    }
}

class IppPrintException(message: String, cause: Throwable? = null) : Exception(message, cause)
