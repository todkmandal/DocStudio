package com.docstudio.core.agent

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

class RelayClientTest {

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

    private fun origin(): String = "http://127.0.0.1:${server.address.port}"

    private fun client(): HttpRelayClient =
        HttpRelayClient(origin(), SHOP_ID, connectTimeoutMs = 2_000, readTimeoutMs = 5_000)

    private fun route(methodAndPath: String, handler: (HttpExchange) -> Unit) {
        handlers[methodAndPath] = handler
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String, contentType: String = "application/json") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun jobsKey() = "POST /api/v1/shops/$SHOP_ID/jobs"
    private fun jobKey() = "GET /api/v1/shops/$SHOP_ID/jobs/job-1"
    private fun cancelKey() = "POST /api/v1/shops/$SHOP_ID/jobs/job-1/cancel"

    @Test
    fun relayAddressNormalisesOriginsAndParsesIntakeLinks() {
        assertEquals("https://relay.example.com", RelayAddress.normalizeBaseUrl("  https://Relay.Example.com/// "))
        assertEquals("https://relay.example.com", RelayAddress.normalizeBaseUrl("https://relay.example.com/some/path"))
        assertEquals("http://127.0.0.1:8787", RelayAddress.normalizeBaseUrl("http://127.0.0.1:8787/"))
        assertNull(RelayAddress.normalizeBaseUrl(""))
        assertNull(RelayAddress.normalizeBaseUrl("relay.example.com"))
        assertNull(RelayAddress.normalizeBaseUrl("ftp://relay.example.com"))
        assertNull(RelayAddress.normalizeBaseUrl("https://"))

        assertEquals(SHOP_ID, RelayAddress.normalizeShopId(" 0123456789ABCDEF "))
        assertNull(RelayAddress.normalizeShopId("short"))
        assertNull(RelayAddress.normalizeShopId("zzzzzzzzzzzzzzzz"))
        assertNull(RelayAddress.normalizeShopId("0123456789abcdef0123456789abcdef0"))
        assertEquals(CODE, RelayAddress.normalizeIntakeCode(" abcd2345 "))
        assertNull(RelayAddress.normalizeIntakeCode("ABC"))
        assertNull(RelayAddress.normalizeIntakeCode("ABCD10I5"))

        val link = RelayAddress.parseIntakeLink("https://relay.example.com/i/$SHOP_ID?c=$CODE")
        assertEquals(RelayPairing("https://relay.example.com", SHOP_ID, CODE), link)
        assertEquals(
            RelayPairing("http://127.0.0.1:8787", SHOP_ID, CODE),
            RelayAddress.parseIntakeLink("http://127.0.0.1:8787/i/$SHOP_ID/?code=abcd2345"),
        )
        assertNull(RelayAddress.parseIntakeLink("https://relay.example.com/i/$SHOP_ID"))
        assertNull(RelayAddress.parseIntakeLink("https://relay.example.com/shop/$SHOP_ID?c=$CODE"))
        assertNull(RelayAddress.parseIntakeLink("not a link"))
        assertNull(RelayAddress.parseIntakeLink(""))
    }

    @Test
    fun relayProtocolBuildsEncodedPaths() {
        val request = AgentPrintRequest(
            title = "Aadhaar & PAN",
            copies = 2,
            duplex = true,
            color = false,
            paper = "Letter",
            fileName = "scan 1.pdf",
            source = "mobile",
        )
        val path = RelayProtocol.jobsPath(SHOP_ID, CODE, request)
        assertEquals(
            "/api/v1/shops/$SHOP_ID/jobs?code=$CODE&title=Aadhaar%20%26%20PAN&copies=2&color=false&duplex=true&paper=Letter&filename=scan%201.pdf&source=mobile",
            path,
        )
        assertEquals("/api/v1/shops/$SHOP_ID/intake?code=$CODE", RelayProtocol.intakePath(SHOP_ID, CODE))
        assertEquals("/api/v1/shops/$SHOP_ID/jobs/job-1?receipt=r%201", RelayProtocol.jobPath(SHOP_ID, "job-1", "r 1"))
        assertEquals("/api/v1/shops/$SHOP_ID/jobs/job-1/cancel?receipt=r%201", RelayProtocol.cancelPath(SHOP_ID, "job-1", "r 1"))
        assertTrue(Regex("^[A-Za-z0-9_.:-]+$").matches(RelayProtocol.newIdempotencyKey()))
        assertEquals(36, RelayProtocol.newIdempotencyKey().length)
    }

    @Test
    fun relayJobDescribesStatuses() {
        val queued = RelayJob(id = "j", status = RelayJobStatus.QUEUED)
        assertTrue(queued.isActive)
        assertFalse(queued.isTerminal)
        assertTrue(queued.canCancel)
        assertEquals("In queue at shop", queued.statusLabel)

        val printing = RelayJob(status = RelayJobStatus.PRINTING)
        assertTrue(printing.isActive)
        assertFalse(printing.canCancel)

        val done = RelayJob(status = RelayJobStatus.DONE)
        assertTrue(done.isTerminal)
        assertFalse(done.isActive)
        assertEquals("Printed — collect at counter", done.statusLabel)

        for (status in listOf(RelayJobStatus.FAILED, RelayJobStatus.CANCELLED, RelayJobStatus.EXPIRED)) {
            assertTrue(RelayJob(status = status).isTerminal)
        }
    }

    @Test
    fun pingAndIntakeParseRelayReplies() = runBlocking {
        route("GET /api/v1/ping") { exchange ->
            respond(
                exchange,
                200,
                """{"service":"docstudio-relay","version":"0.1.0","protocol":1,"retentionHours":24,"authRequired":false,"extra":true}""",
            )
        }
        route("GET /api/v1/shops/$SHOP_ID/intake") { exchange ->
            assertEquals("code=$CODE", exchange.requestURI.rawQuery)
            respond(
                exchange,
                200,
                """{"shop":{"id":"$SHOP_ID","name":"Sharma Digital Seva"},"limits":{"maxBytes":1048576,"formats":["application/pdf"],"retentionHours":24},"papers":["A3","A4","A5","Letter","Legal","Custom"]}""",
            )
        }
        val subject = client()
        val ping = subject.ping()
        assertTrue(ping.isCompatible)
        assertEquals("0.1.0", ping.version)
        assertEquals(24.0, ping.retentionHours, 0.0)

        val intake = subject.intake(" abcd2345 ")
        assertEquals("Sharma Digital Seva", intake.shop.name)
        assertEquals(SHOP_ID, intake.shop.id)
        assertEquals(1_048_576L, intake.limits.maxBytes)
        assertEquals(24.0, intake.limits.retentionHours, 0.0)

        handlers.clear()
        route("GET /api/v1/ping") { exchange ->
            respond(exchange, 200, """{"service":"docstudio-relay","version":"9.0.0","protocol":2}""")
        }
        val future = subject.ping()
        assertFalse(future.isCompatible)
        assertEquals(2, future.protocol)
    }

    @Test
    fun submitJobUploadsRawPdfWithOptionsHeadersAndIdempotencyKey() = runBlocking {
        val pdf = "%PDF-1.4\n%relay test\n".toByteArray()
        var method = ""
        var query = ""
        var contentType = ""
        var intakeHeader: String? = null
        var idemHeader: String? = null
        var fileNameHeader: String? = null
        var received = ByteArray(0)
        route(jobsKey()) { exchange ->
            method = exchange.requestMethod
            query = exchange.requestURI.rawQuery ?: ""
            contentType = exchange.requestHeaders.getFirst("Content-Type") ?: ""
            intakeHeader = exchange.requestHeaders.getFirst(RelayProtocol.HEADER_INTAKE_CODE)
            idemHeader = exchange.requestHeaders.getFirst(RelayProtocol.HEADER_IDEMPOTENCY)
            fileNameHeader = exchange.requestHeaders.getFirst(RelayProtocol.HEADER_FILE_NAME)
            received = exchange.requestBody.readBytes()
            respond(
                exchange,
                201,
                """{"job":{"id":"job-1","title":"Passport sheet","fileName":"Passport sheet.pdf","bytes":${pdf.size},"copies":2,"color":false,"duplex":true,"paper":"Letter","status":"queued","source":"mobile","createdAt":1000,"expiresAt":86401000},"receiptToken":"receipt-1","deduplicated":false}""",
            )
        }
        val request = AgentPrintRequest(
            title = "Passport sheet",
            copies = 2,
            duplex = true,
            color = false,
            paper = "Letter",
            fileName = "Passport sheet.pdf",
        )
        val envelope = client().submitJob(request, pdf, "abcd2345", "idem-1")

        assertEquals("POST", method)
        assertEquals("application/pdf", contentType)
        assertEquals("ABCD2345", intakeHeader)
        assertEquals("idem-1", idemHeader)
        assertEquals("Passport%20sheet.pdf", fileNameHeader)
        assertTrue(received.contentEquals(pdf))
        assertTrue(query.contains("code=ABCD2345"))
        assertTrue(query.contains("title=Passport%20sheet"))
        assertTrue(query.contains("copies=2"))
        assertTrue(query.contains("color=false"))
        assertTrue(query.contains("duplex=true"))
        assertTrue(query.contains("paper=Letter"))
        assertTrue(query.contains("filename=Passport%20sheet.pdf"))
        assertTrue(query.contains("source=mobile"))
        assertFalse(envelope.deduplicated)
        assertEquals("receipt-1", envelope.receiptToken)
        assertEquals("job-1", envelope.job?.id)
        assertEquals(RelayJobStatus.QUEUED, envelope.job?.status)
        assertEquals(2, envelope.job?.copies)
        assertEquals(86_401_000L, envelope.job?.expiresAt)
    }

    @Test
    fun submitJobReturnsDeduplicatedJobFromIdempotentRetry() = runBlocking {
        route(jobsKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(
                exchange,
                200,
                """{"job":{"id":"job-1","title":"Recovered","status":"queued"},"receiptToken":"receipt-1","deduplicated":true,"reason":"idempotency"}""",
            )
        }
        val envelope = client().submitJob(AgentPrintRequest(title = "Recovered"), "%PDF-1.4\n".toByteArray(), CODE, "idem-2")
        assertTrue(envelope.deduplicated)
        assertEquals("idempotency", envelope.reason)
        assertEquals("job-1", envelope.job?.id)
        assertEquals("receipt-1", envelope.receiptToken)
    }

    @Test
    fun submitJobRequiresReceiptTokenAndPdf() = runBlocking {
        route(jobsKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 201, """{"job":{"id":"job-1","status":"queued"},"receiptToken":""}""")
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), "%PDF-1.4\n".toByteArray(), CODE, "idem-3")
            fail("expected RelayProtocolException")
        } catch (error: RelayProtocolException) {
            assertTrue(error.message!!.contains("receipt"))
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), ByteArray(0), CODE, "idem-3")
            fail("expected RelayProtocolException")
        } catch (error: RelayProtocolException) {
            assertTrue(error.message!!.contains("empty"))
        }
    }

    @Test
    fun jobStatusUsesReceiptTokenAndParsesJob() = runBlocking {
        var query = ""
        route(jobKey()) { exchange ->
            query = exchange.requestURI.rawQuery ?: ""
            respond(
                exchange,
                200,
                """{"job":{"id":"job-1","title":"Passport sheet","status":"printing","copies":2,"paper":"Letter","error":""},"serverTime":123456}""",
            )
        }
        val job = client().job("job-1", "receipt-1")
        assertEquals("receipt=receipt-1", query)
        assertEquals("job-1", job.id)
        assertEquals(RelayJobStatus.PRINTING, job.status)
        assertTrue(job.isActive)
        assertEquals("Printing at shop…", job.statusLabel)
    }

    @Test
    fun cancelJobHandlesCancelledAndAlreadyPrintingReplies() = runBlocking {
        route(cancelKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 200, """{"job":{"id":"job-1","status":"cancelled","error":"Cancelled by customer"}}""")
        }
        val cancelled = client().cancelJob("job-1", "receipt-1")
        assertTrue(cancelled.cancelled)
        assertEquals(RelayJobStatus.CANCELLED, cancelled.job.status)

        handlers.clear()
        route(cancelKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(
                exchange,
                409,
                """{"error":"The document is already printing at the shop.","job":{"id":"job-1","status":"printing"}}""",
            )
        }
        val refused = client().cancelJob("job-1", "receipt-1")
        assertFalse(refused.cancelled)
        assertEquals("The document is already printing at the shop.", refused.message)
        assertEquals(RelayJobStatus.PRINTING, refused.job.status)
    }

    @Test
    fun relayErrorsBecomeFriendlyExceptions() = runBlocking {
        route(jobsKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 403, """{"error":"Invalid or expired intake code"}""")
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), "%PDF-1.4\n".toByteArray(), CODE, "idem-4")
            fail("expected RelayHttpException")
        } catch (error: RelayHttpException) {
            assertEquals(403, error.status)
            assertEquals("Invalid or expired intake code", error.message)
        }

        handlers.clear()
        route(jobsKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 403, """{"error":""}""")
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), "%PDF-1.4\n".toByteArray(), CODE, "idem-4")
            fail("expected RelayHttpException")
        } catch (error: RelayHttpException) {
            assertTrue(error.message!!.contains("intake code"))
        }

        handlers.clear()
        route(jobsKey()) { exchange ->
            exchange.requestBody.readBytes()
            respond(exchange, 413, """{"error":"This PDF is larger than the relay upload limit."}""")
        }
        try {
            client().submitJob(AgentPrintRequest(title = "x"), "%PDF-1.4\n".toByteArray(), CODE, "idem-4")
            fail("expected RelayHttpException")
        } catch (error: RelayHttpException) {
            assertEquals(413, error.status)
            assertTrue(error.message!!.contains("upload limit"))
        }

        handlers.clear()
        route(jobKey()) { exchange -> respond(exchange, 404, """{"error":"job not found"}""") }
        try {
            client().job("job-1", "wrong")
            fail("expected RelayHttpException")
        } catch (error: RelayHttpException) {
            assertEquals(404, error.status)
            assertTrue(error.message!!.contains("expired"))
        }

        handlers.clear()
        route("GET /api/v1/ping") { exchange -> respond(exchange, 200, "not json at all") }
        try {
            client().ping()
            fail("expected RelayProtocolException")
        } catch (error: RelayProtocolException) {
            assertTrue(error.message!!.contains("Unexpected response"))
        }

        handlers.clear()
        route(jobKey()) { exchange -> respond(exchange, 200, """{"job":null}""") }
        try {
            client().job("job-1", "receipt-1")
            fail("expected RelayProtocolException")
        } catch (error: RelayProtocolException) {
            assertTrue(error.message!!.contains("empty print job"))
        }
    }

    @Test
    fun unreachableRelayThrowsUnreachableException() = runBlocking {
        val freePort = ServerSocket(0).use { it.localPort }
        val subject = HttpRelayClient(
            "http://127.0.0.1:$freePort/",
            SHOP_ID,
            connectTimeoutMs = 400,
            readTimeoutMs = 400,
        )
        assertEquals("http://127.0.0.1:$freePort", subject.baseUrl)
        try {
            subject.ping()
            fail("expected RelayUnreachableException")
        } catch (error: RelayUnreachableException) {
            assertTrue(error.message!!.contains("127.0.0.1:$freePort"))
            assertTrue(error.message!!.contains("internet"))
            assertNotNull(error.cause)
        }
    }

    private companion object {
        const val SHOP_ID = "0123456789abcdef"
        const val CODE = "ABCD2345"
    }
}
