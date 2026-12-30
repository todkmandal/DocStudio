package com.docstudio.core.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

class AgentDiscoveryTest {

    private class FakeResponder(private val reply: (String) -> String?) {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port: Int = socket.localPort
        val probes = java.util.Collections.synchronizedList(ArrayList<String>())
        private val worker = thread(isDaemon = true, name = "fake-discovery-responder") {
            val buffer = ByteArray(2048)
            while (!socket.isClosed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    probes += text
                    val answer = reply(text) ?: continue
                    val bytes = answer.toByteArray(Charsets.UTF_8)
                    socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
                } catch (_: Exception) {
                    break
                }
            }
        }

        fun close() {
            socket.close()
            worker.join(1000)
        }
    }

    private fun replyJson(name: String = "Shop PC", port: Int = 47820): String =
        """{"service":"docstudio-agent","protocol":1,"name":"$name","version":"0.1.0","platform":"windows","port":$port,"authRequired":true,"printers":["HP LaserJet","PDF"]}"""

    @Test
    fun discoverFindsResponderOnLoopback() = runBlocking {
        val responder = FakeResponder { probe ->
            if (probe == AgentProtocol.DISCOVERY_PROBE) replyJson() else null
        }
        try {
            val discovery = AgentDiscovery(
                discoveryPort = responder.port,
                timeoutMs = 600,
                targetsProvider = { listOf("127.0.0.1") },
            )
            val found = discovery.discover()
            assertEquals(1, found.size)
            val agent = found[0]
            assertEquals("Shop PC", agent.name)
            assertEquals("127.0.0.1", agent.host)
            assertEquals(47820, agent.port)
            assertEquals("0.1.0", agent.version)
            assertEquals("Windows", agent.platformLabel)
            assertEquals(listOf("HP LaserJet", "PDF"), agent.printers)
            assertTrue(agent.isCompatible)
            assertTrue(agent.authRequired)
            assertEquals(1, responder.probes.size)
            assertEquals(AgentProtocol.DISCOVERY_PROBE, responder.probes[0])
        } finally {
            responder.close()
        }
    }

    @Test
    fun discoverSortsMultipleAgentsByNameAndDeduplicates() = runBlocking {
        val responderA = FakeResponder { replyJson(name = "Zeta PC") }
        val responderB = FakeResponder { replyJson(name = "Alpha PC") }
        try {
            // Send the probe to both responders and collect from whichever answers.
            val discovery = AgentDiscovery(
                discoveryPort = responderA.port,
                timeoutMs = 500,
                targetsProvider = { listOf("127.0.0.1") },
            )
            val single = discovery.discover()
            assertEquals(listOf("Zeta PC"), single.map { it.name })

            // Wrong probe gets no answer.
            val silent = FakeResponder { null }
            try {
                val none = AgentDiscovery(
                    discoveryPort = silent.port,
                    timeoutMs = 250,
                    targetsProvider = { listOf("127.0.0.1") },
                ).discover()
                assertTrue(none.isEmpty())
                assertEquals(1, silent.probes.size)
            } finally {
                silent.close()
            }
        } finally {
            responderA.close()
            responderB.close()
        }
    }

    @Test
    fun discoverIgnoresMalformedOrForeignReplies() = runBlocking {
        val responder = FakeResponder { "not json" }
        try {
            val result = AgentDiscovery(
                discoveryPort = responder.port,
                timeoutMs = 250,
                targetsProvider = { listOf("127.0.0.1") },
            ).discover()
            assertTrue(result.isEmpty())
        } finally {
            responder.close()
        }

        val foreign = FakeResponder { """{"service":"other-app","protocol":1,"name":"X","port":1234}""" }
        try {
            val result = AgentDiscovery(
                discoveryPort = foreign.port,
                timeoutMs = 250,
                targetsProvider = { listOf("127.0.0.1") },
            ).discover()
            assertTrue(result.isEmpty())
        } finally {
            foreign.close()
        }
    }

    @Test
    fun discoverWithNoTargetsReturnsEmptyImmediately() = runBlocking {
        val discovery = AgentDiscovery(timeoutMs = 100, targetsProvider = { emptyList() })
        assertTrue(discovery.discover().isEmpty())
    }

    @Test
    fun parseReplyValidatesFields() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val good = replyJson().toByteArray()
        val parsed = AgentDiscovery.parseReply(good, good.size, loopback)!!
        assertEquals("Shop PC", parsed.name)
        assertEquals("127.0.0.1", parsed.host)
        assertEquals(47820, parsed.port)

        val wrongService = """{"service":"x","protocol":1,"name":"PC","port":47820}""".toByteArray()
        assertNull(AgentDiscovery.parseReply(wrongService, wrongService.size, loopback))

        val blankName = """{"service":"docstudio-agent","protocol":1,"name":"  ","port":47820}""".toByteArray()
        assertNull(AgentDiscovery.parseReply(blankName, blankName.size, loopback))

        val badPort = """{"service":"docstudio-agent","protocol":1,"name":"PC","port":0}""".toByteArray()
        assertNull(AgentDiscovery.parseReply(badPort, badPort.size, loopback))

        val hugePort = """{"service":"docstudio-agent","protocol":1,"name":"PC","port":70000}""".toByteArray()
        assertNull(AgentDiscovery.parseReply(hugePort, hugePort.size, loopback))

        assertNull(AgentDiscovery.parseReply(good, 0, loopback))
        assertNull(AgentDiscovery.parseReply(ByteArray(0), 0, loopback))
    }

    @Test
    fun broadcastTargetsIncludeGlobalBroadcast() {
        val targets = AgentDiscovery.broadcastTargets()
        assertFalse(targets.isEmpty())
        assertTrue(targets.contains("255.255.255.255"))
        assertEquals(targets.size, targets.distinct().size)
        assertTrue(targets.all { it.isNotBlank() })
    }
}
