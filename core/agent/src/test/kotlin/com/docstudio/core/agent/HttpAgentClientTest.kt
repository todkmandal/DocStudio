package com.docstudio.core.agent

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

class HttpAgentClientTest {

    private lateinit var server: HttpServer
    private val handlers = ConcurrentHashMap<String, (HttpExchange) -> Unit>()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                val handler = handlers[exchange.requestMethod + " " + exchange.requestURI.path]
                if (handler == null) {
                    respond(exchange, 404, """{"error":"not found"}""")
                } else {
                    handler(exchange)
                }
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun port(): Int = server.address.port

    private fun endpoint(token: String = "TESTTOKEN"): AgentEndpoint =
        AgentEndpoint("127.0.0.1", port(), token)

    private fun client(token: String = "TESTTOKEN"): HttpAgentClient =
        HttpAgentClient(endpoint(token), connectTimeoutMs = 2_000, readTimeoutMs = 5_000)

    private fun respond(exchange: HttpExchange, status: Int, body: String, contentType: String = "application/json") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun route(methodAndPath: String, handler: (HttpExchange) -> Unit) {
        handlers[methodAndPath] = handler
    }

    @Test
    fun pingDoesNotSendTokenAndParsesResponse() = runBlocking {
        var tokenHeader: String? = "unset"
        route("GET /api/v1/ping") { exchange ->
            tokenHeader = exchange.requestHeaders.getFirst(AgentProtocol.TOKEN_HEADER)
            respond(
                exchange,
                200,
                """{"service":"docstudio-agent","version":"0.1.0","protocol":1,"name":"Shop PC","platform":"windows","authRequired":true,"extra":1}""",
            )
        }
        val ping = client().ping()
        assertEquals("Shop PC", ping.name)
        assertEquals("0.1.0", ping.version)
        assertEquals(1, ping.protocol)
        assertEquals("Windows", ping.platformLabel)
        assertEquals(null, tokenHeader)
    }

    @Test
    fun printersSendTokenHeaderAndParseList() = runBlocking {
        var tokenHeader: String? = null
        route("GET /api/v1/printers") { exchange ->
            tokenHeader = exchange.requestHeaders.getFirst(AgentProtocol.TOKEN_HEADER)
            respond(
                exchange,
                200,
                """{"printers":[{"name":"HP LaserJet","isDefault":true,"status":"idle","driver":"HP","port":"USB001"},{"name":"PDF","isDefault":false,"status":"idle"}],"default":"HP LaserJet"}""",
            )
        }
        val response = client().printers()
        assertEquals("TESTTOKEN", tokenHeader)
        assertEquals(2, response.printers.size)
        assertEquals("HP LaserJet", response.default)
        assertTrue(response.printers[0].isDefault)
        assertEquals("PDF", response.printers[1].name)
    }

    @Test
    fun submitJobPostsRawPdfWithQueryAndReturnsJob() = runBlocking {
        val pdf = "%PDF-1.4\n%test\n".toByteArray()
        var method = ""
        var query = ""
        var contentType = ""
        var tokenHeader: String? = null
        var received = ByteArray(0)
        route("POST /api/v1/jobs") { exchange ->
            method = exchange.requestMethod
            query = exchange.requestURI.rawQuery ?: ""
            contentType = exchange.requestHeaders.getFirst("Content-Type") ?: ""
            tokenHeader = exchange.requestHeaders.getFirst(AgentProtocol.TOKEN_HEADER)
            received = exchange.requestBody.readBytes()
            respond(
                exchange,
                201,
                """{"job":{"id":"job123","title":"Passport sheet","printer":"HP LaserJet","copies":2,"duplex":true,"color":false,"paper":"A4","status":"queued","source":"mobile","fileName":"Passport sheet.pdf","bytes":${pdf.size}}}""",
            )
        }
        val job = client().submitJob(
            AgentPrintRequest(
                title = "Passport sheet",
                printer = "HP LaserJet",
                copies = 2,
                duplex = true,
                color = false,
                paper = "A4",
                fileName = "Passport sheet.pdf",
            ),
            pdf,
        )
        assertEquals("POST", method)
        assertEquals("application/pdf", contentType)
        assertEquals("TESTTOKEN", tokenHeader)
        assertTrue(received.contentEquals(pdf))
        assertTrue(query.contains("title=Passport%20sheet"))
        assertTrue(query.contains("printer=HP%20LaserJet"))
        assertTrue(query.contains("copies=2"))
        assertTrue(query.contains("duplex=true"))
        assertTrue(query.contains("color=false"))
        assertTrue(query.contains("paper=A4"))
        assertTrue(query.contains("filename=Passport%20sheet.pdf"))
        assertTrue(query.contains("source=mobile"))
        assertEquals("job123", job.id)
        assertEquals(AgentJobStatus.QUEUED, job.status)
        assertEquals(2, job.copies)
        assertTrue(job.duplex)
        assertFalse(job.color)
    }

    @Test
    fun jobListGetAndDeleteUseTokenAndParseJson() = runBlocking {
        route("GET /api/v1/jobs") { exchange ->
            assertEquals("TESTTOKEN", exchange.requestHeaders.getFirst(AgentProtocol.TOKEN_HEADER))
            respond(
                exchange,
                200,
                """{"jobs":[{"id":"b","status":"printing"},{"id":"a","status":"done","printer":"HP"}]}""",
            )
        }
        route("GET /api/v1/jobs/a") { exchange ->
            respond(exchange, 200, """{"job":{"id":"a","status":"done","printer":"HP","copies":1}}""")
        }
        route("DELETE /api/v1/jobs/a") { exchange ->
            respond(exchange, 200, """{"deleted":true,"job":{"id":"a","status":"done"}}""")
        }
        val subject = client()
        val jobs = subject.jobs()
        assertEquals(listOf("b", "a"), jobs.map { it.id })
        assertEquals("Printing on PC…", jobs[0].statusLabel)
        val job = subject.job("a")
        assertEquals("HP", job.printer)
        assertEquals("Printed", job.statusLabel)
        assertTrue(subject.deleteJob("a"))
    }

    @Test
    fun httpErrorsBecomeFriendlyAgentHttpExceptions() = runBlocking {
        route("GET /api/v1/printers") { exchange ->
            respond(exchange, 401, """{"error":"invalid or missing pairing token"}""")
        }
        try {
            client().printers()
            fail("expected AgentHttpException")
        } catch (error: AgentHttpException) {
            assertEquals(401, error.status)
            assertTrue(error.message!!.contains("Pairing token is wrong"))
        }

        handlers.clear()
        route("DELETE /api/v1/jobs/busy") { exchange ->
            respond(exchange, 409, """{"error":"job is currently printing","job":{"id":"busy","status":"printing"}}""")
        }
        try {
            client().deleteJob("busy")
            fail("expected AgentHttpException")
        } catch (error: AgentHttpException) {
            assertEquals(409, error.status)
            assertTrue(error.message!!.contains("printing"))
        }

        handlers.clear()
        route("POST /api/v1/jobs") { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 400, """{"error":"file is not a PDF document"}""")
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), "%PDF".toByteArray())
            fail("expected AgentHttpException")
        } catch (error: AgentHttpException) {
            assertEquals(400, error.status)
            assertEquals("file is not a PDF document", error.message)
        }
    }

    @Test
    fun malformedSuccessResponseBecomesProtocolException() = runBlocking {
        route("GET /api/v1/ping") { exchange -> respond(exchange, 200, "not json at all") }
        try {
            client().ping()
            fail("expected AgentProtocolException")
        } catch (error: AgentProtocolException) {
            assertTrue(error.message!!.contains("Unexpected response"))
        }

        handlers.clear()
        route("GET /api/v1/jobs/none") { exchange -> respond(exchange, 200, """{"job":null}""") }
        try {
            client().job("none")
            fail("expected AgentProtocolException")
        } catch (error: AgentProtocolException) {
            assertTrue(error.message!!.contains("empty job"))
        }
    }

    @Test
    fun submitJobValidatesLocallyBeforeNetwork() = runBlocking {
        val subject = client()
        try {
            subject.submitJob(AgentPrintRequest(title = "empty"), ByteArray(0))
            fail("expected AgentProtocolException")
        } catch (error: AgentProtocolException) {
            assertTrue(error.message!!.contains("empty"))
        }
        val tooBig = ByteArray(AgentProtocol.MAX_PDF_BYTES.toInt() + 1)
        try {
            subject.submitJob(AgentPrintRequest(title = "big"), tooBig)
            fail("expected AgentProtocolException")
        } catch (error: AgentProtocolException) {
            assertTrue(error.message!!.contains("100 MB"))
        }
    }

    @Test
    fun unreachableAgentThrowsUnreachableException() = runBlocking {
        val freePort = ServerSocket(0).use { it.localPort }
        val subject = HttpAgentClient(
            AgentEndpoint("127.0.0.1", freePort, "TESTTOKEN"),
            connectTimeoutMs = 400,
            readTimeoutMs = 400,
        )
        try {
            subject.ping()
            fail("expected AgentUnreachableException")
        } catch (error: AgentUnreachableException) {
            assertTrue(error.message!!.contains("127.0.0.1:$freePort"))
            assertTrue(error.message!!.contains("same Wi-Fi"))
        }
    }

    @Test
    fun convertOfficeToPdfUploadsBytesAndReturnsPdf() = runBlocking {
        var method = ""
        var path = ""
        var contentType = ""
        var token: String? = null
        var received = ByteArray(0)
        route("POST /api/v1/convert") { exchange ->
            method = exchange.requestMethod
            path = exchange.requestURI.toString()
            contentType = exchange.requestHeaders.getFirst("Content-Type") ?: ""
            token = exchange.requestHeaders.getFirst(AgentProtocol.TOKEN_HEADER)
            received = exchange.requestBody.readBytes()
            respond(exchange, 200, "%PDF-1.4 converted", "application/pdf")
        }
        val result = client().convertOfficeToPdf("Report.DOCX", "hello-office".toByteArray())
        assertEquals("POST", method)
        assertTrue(path.startsWith("/api/v1/convert?filename=Report.DOCX"))
        assertEquals("application/octet-stream", contentType)
        assertEquals("TESTTOKEN", token)
        assertEquals("hello-office", String(received))
        assertEquals("Report.pdf", result.fileName)
        assertEquals("%PDF-1.4 converted", String(result.bytes))
    }
}
