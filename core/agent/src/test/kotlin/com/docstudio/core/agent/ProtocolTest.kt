package com.docstudio.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun pingJsonFromAgentDecodesWithUnknownFieldsIgnored() {
        val json = """{"service":"docstudio-agent","version":"0.1.0","protocol":1,"name":"Smoke PC","platform":"windows","authRequired":true,"futureField":"ignored"}"""
        val ping = AgentProtocol.json.decodeFromString(AgentPing.serializer(), json)
        assertEquals("docstudio-agent", ping.service)
        assertEquals("0.1.0", ping.version)
        assertEquals(1, ping.protocol)
        assertEquals("Smoke PC", ping.name)
        assertEquals("Windows", ping.platformLabel)
        assertTrue(ping.isCompatible)
        assertTrue(ping.authRequired)
        assertFalse(ping.copy(protocol = 2).isCompatible)
    }

    @Test
    fun printersJsonDecodesAndBuildsStatusLabels() {
        val json = """{"printers":[{"name":"HP LaserJet","isDefault":true,"status":"idle","driver":"HP Universal","port":"USB001"},{"name":"PDF","isDefault":false,"status":"offline"},{"name":"Office","status":"disabled"}],"default":"HP LaserJet"}"""
        val response = AgentProtocol.json.decodeFromString(AgentPrintersResponse.serializer(), json)
        assertEquals(3, response.printers.size)
        assertEquals("HP LaserJet", response.default)
        val hp = response.printers[0]
        assertTrue(hp.isDefault)
        assertEquals("Ready", hp.statusLabel)
        assertEquals("USB001", hp.port)
        assertEquals("HP Universal", hp.driver)
        assertEquals("Offline", response.printers[1].statusLabel)
        assertEquals("Disabled", response.printers[2].statusLabel)
        assertEquals("", AgentPrinter(name = "X").statusLabel)
    }

    @Test
    fun jobEnvelopeDecodesLifecycleStates() {
        val queued = AgentProtocol.json.decodeFromString(
            AgentJobEnvelope.serializer(),
            """{"job":{"id":"a1b2","title":"Passport","printer":"HP","copies":2,"duplex":true,"color":false,"paper":"A4","status":"queued","source":"usb","fileName":"sheet.pdf","bytes":1234,"createdAt":"2026-01-01T10:00:00Z","updatedAt":"2026-01-01T10:00:00Z"}}""",
        ).job!!
        assertEquals("a1b2", queued.id)
        assertEquals(2, queued.copies)
        assertTrue(queued.duplex)
        assertFalse(queued.color)
        assertTrue(queued.isActive)
        assertFalse(queued.isTerminal)
        assertEquals("Queued on PC", queued.statusLabel)

        val printing = queued.copy(status = AgentJobStatus.PRINTING)
        assertTrue(printing.isActive)
        assertEquals("Printing on PC…", printing.statusLabel)

        val done = queued.copy(status = AgentJobStatus.DONE)
        assertFalse(done.isActive)
        assertTrue(done.isTerminal)
        assertEquals("Printed", done.statusLabel)

        assertEquals("Print failed", queued.copy(status = AgentJobStatus.FAILED).statusLabel)
        assertTrue(queued.copy(status = AgentJobStatus.CANCELLED).isTerminal)
        assertEquals("queued", AgentJob().status)
    }

    @Test
    fun jobsEnvelopeAndErrorBodyDecode() {
        val jobs = AgentProtocol.json.decodeFromString(
            AgentJobsEnvelope.serializer(),
            """{"jobs":[{"id":"1","status":"done"},{"id":"2","status":"failed","error":"printer offline"}]}""",
        ).jobs
        assertEquals(2, jobs.size)
        assertEquals("printer offline", jobs[1].error)
        val empty = AgentProtocol.json.decodeFromString(AgentJobsEnvelope.serializer(), """{"jobs":[]}""")
        assertTrue(empty.jobs.isEmpty())
        val error = AgentProtocol.json.decodeFromString(AgentErrorBody.serializer(), """{"error":"invalid token"}""")
        assertEquals("invalid token", error.error)
    }

    @Test
    fun discoveryJsonDecodes() {
        val json = """{"service":"docstudio-agent","protocol":1,"name":"CSC PC","version":"0.1.0","platform":"linux","port":47820,"authRequired":true,"printers":["HP","PDF"]}"""
        val response = AgentProtocol.json.decodeFromString(AgentDiscoveryResponse.serializer(), json)
        assertEquals("CSC PC", response.name)
        assertEquals("linux", response.platform)
        assertEquals(47820, response.port)
        assertEquals(listOf("HP", "PDF"), response.printers)
        assertTrue(response.authRequired)
    }

    @Test
    fun jobsQueryEncodesAllParameters() {
        val query = AgentProtocol.jobsQuery(
            AgentPrintRequest(
                title = "Passport sheet & photo",
                printer = "HP LaserJet",
                copies = 2,
                duplex = true,
                color = false,
                paper = "A4",
                fileName = "passport sheet.pdf",
                source = "mobile",
            ),
        )
        assertTrue(query.contains("title=Passport%20sheet%20%26%20photo"))
        assertTrue(query.contains("printer=HP%20LaserJet"))
        assertTrue(query.contains("copies=2"))
        assertTrue(query.contains("duplex=true"))
        assertTrue(query.contains("color=false"))
        assertTrue(query.contains("paper=A4"))
        assertTrue(query.contains("filename=passport%20sheet.pdf"))
        assertTrue(query.contains("source=mobile"))
        assertFalse(query.contains("+"))

        val minimal = AgentProtocol.jobsQuery(
            AgentPrintRequest(title = "Doc", printer = "  ", paper = "", copies = 0),
        )
        assertFalse(minimal.contains("printer="))
        assertFalse(minimal.contains("paper="))
        assertTrue(minimal.contains("copies=1"))
        assertTrue(minimal.contains("color=true"))
        assertTrue(minimal.contains("duplex=false"))
    }

    @Test
    fun jobPathEncodesId() {
        assertEquals("/api/v1/jobs/abc123", AgentProtocol.jobPath("abc123"))
        assertEquals("/api/v1/jobs/a%20b", AgentProtocol.jobPath("a b"))
    }

    @Test
    fun agentAddressParsesCommonInputs() {
        assertEquals("192.168.1.5" to 47820, AgentAddress.parse("192.168.1.5"))
        assertEquals("192.168.1.5" to 47820, AgentAddress.parse("  192.168.1.5  "))
        assertEquals("192.168.1.5" to 50000, AgentAddress.parse("http://192.168.1.5:50000/"))
        assertEquals("10.0.0.7" to 1234, AgentAddress.parse("https://10.0.0.7:1234/api"))
        assertEquals("shop-pc.local" to 47820, AgentAddress.parse("shop-pc.local"))
        assertEquals("fe80::1" to 47820, AgentAddress.parse("[fe80::1]:47820"))
        assertEquals("fe80::1" to 47820, AgentAddress.parse("[fe80::1]"))
        assertEquals("fe80::1" to 47820, AgentAddress.parse("fe80::1"))
    }

    @Test
    fun agentAddressRejectsInvalidInputs() {
        assertNull(AgentAddress.parse(""))
        assertNull(AgentAddress.parse("   "))
        assertNull(AgentAddress.parse("http://"))
        assertNull(AgentAddress.parse("192.168.1.5:99999"))
        assertNull(AgentAddress.parse("192.168.1.5:0"))
        assertNull(AgentAddress.parse("192.168.1.5:abc"))
        assertNull(AgentAddress.parse("[fe80::1"))
        assertNull(AgentAddress.parse("[]:47820"))
        assertNull(AgentAddress.parse("two words"))
        assertEquals("", AgentAddress.cleanHost("bad:port"))
        assertEquals("192.168.1.5", AgentAddress.cleanHost("http://192.168.1.5:47820"))
    }

    @Test
    fun endpointBuildsBaseUrlForIpv4AndIpv6() {
        assertEquals("http://192.168.1.5:47820", AgentEndpoint("192.168.1.5").baseUrl)
        assertEquals("http://192.168.1.5:1234", AgentEndpoint("192.168.1.5", 1234, "T").baseUrl)
        assertEquals("http://[fe80::1]:47820", AgentEndpoint("fe80::1").baseUrl)
        assertEquals("http://[fe80::1]:47820", AgentEndpoint("[fe80::1]").baseUrl)
        assertEquals("192.168.1.5:47820", AgentEndpoint("192.168.1.5").displayAddress)
    }

    @Test
    fun friendlyHttpMessagesHideRawAuthErrors() {
        assertTrue(friendlyHttpMessage(401, "invalid or missing pairing token").contains("Pairing token is wrong"))
        assertTrue(friendlyHttpMessage(403, "").contains("Pairing token"))
        assertEquals("job is currently printing", friendlyHttpMessage(409, "job is currently printing"))
        assertEquals("Print queue is full", friendlyHttpMessage(503, "Print queue is full"))
        assertTrue(friendlyHttpMessage(413, "").contains("larger than"))
        assertTrue(friendlyHttpMessage(413, "document exceeds 50 MB conversion limit").contains("50 MB"))
        assertEquals("custom failure", friendlyHttpMessage(500, "custom failure"))
        assertEquals("PC agent error (HTTP 418).", friendlyHttpMessage(418, ""))
        assertEquals("copies must be a number", friendlyHttpMessage(400, "copies must be a number"))
    }
}
