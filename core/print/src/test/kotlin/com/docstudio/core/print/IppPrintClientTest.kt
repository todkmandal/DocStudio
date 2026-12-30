package com.docstudio.core.print

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IppPrintClientTest {

    private val client = IppPrintClient()

    @Test
    fun normalizeAcceptsPlainHost() {
        val normalized = client.normalizePrinterUri("192.168.1.50")
        requireNotNull(normalized)
        assertEquals("http://192.168.1.50:631/ipp/print", normalized.httpUrl)
        assertEquals("ipp://192.168.1.50:631/ipp/print", normalized.ippUri)
    }

    @Test
    fun normalizeAcceptsIpps() {
        val normalized = client.normalizePrinterUri("ipps://printer.local:8443/ipp/print")
        requireNotNull(normalized)
        assertEquals("https://printer.local:8443/ipp/print", normalized.httpUrl)
        assertEquals("ipps://printer.local:8443/ipp/print", normalized.ippUri)
    }

    @Test
    fun normalizeRejectsBadInput() {
        assertNull(client.normalizePrinterUri(""))
        assertNull(client.normalizePrinterUri("not a uri with spaces"))
    }

    @Test
    fun buildPrintJobRequestContainsPdfPayload() {
        val pdf = "%PDF-1.4 test".toByteArray()
        val bytes = client.buildPrintJobRequest(
            IppPrintClient.Request(
                printerUri = "ipp://192.168.1.50/ipp/print",
                pdf = pdf,
                jobName = "Doc",
                copies = 2,
                color = false,
                duplex = true,
            ),
            ippPrinterUri = "ipp://192.168.1.50/ipp/print",
        )
        assertTrue(bytes.size > pdf.size)
        assertEquals(0x01, bytes[0].toInt() and 0xff)
        assertEquals(0x01, bytes[1].toInt() and 0xff)
        // Print-Job operation 0x0002
        assertEquals(0x00, bytes[2].toInt() and 0xff)
        assertEquals(0x02, bytes[3].toInt() and 0xff)
        val tail = bytes.copyOfRange(bytes.size - pdf.size, bytes.size).toString(Charsets.UTF_8)
        assertEquals("%PDF-1.4 test", tail)
        assertEquals(0, client.parseIppStatus(byteArrayOf(0x01, 0x01, 0x00, 0x00, 0, 0, 0, 1)))
    }

    @Test
    fun buildGetPrinterAttributesRequestHasOperation() {
        val bytes = client.buildGetPrinterAttributesRequest("ipp://192.168.1.50/ipp/print")
        assertEquals(0x01, bytes[0].toInt() and 0xff)
        assertEquals(0x01, bytes[1].toInt() and 0xff)
        // Get-Printer-Attributes operation 0x000B
        assertEquals(0x00, bytes[2].toInt() and 0xff)
        assertEquals(0x0B, bytes[3].toInt() and 0xff)
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("printer-uri"))
    }
}
