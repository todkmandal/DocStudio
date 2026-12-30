package com.docstudio.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportManagerTest {

    private val manager = TransportManager()

    @Test
    fun lanAgentIsPreferredWhenPairedAndReachable() {
        val context = TransportContext(
            agentPaired = true,
            agentReachable = true,
            systemPrintAvailable = true,
            relayPaired = true,
            internetAvailable = true,
        )
        val plan = manager.plan(context)
        assertEquals(PrintTransport.LAN_AGENT, plan.primary)
        assertEquals(listOf(PrintTransport.SYSTEM_PRINT, PrintTransport.CLOUD_RELAY), plan.fallbacks)
        assertEquals(listOf(PrintTransport.LAN_AGENT, PrintTransport.SYSTEM_PRINT, PrintTransport.CLOUD_RELAY), plan.available)
        assertTrue(plan.hasAny)
        assertEquals(PrintTransport.LAN_AGENT, manager.preferred(context))
    }

    @Test
    fun unreachableOrUnpairedAgentIsSkipped() {
        val pairedButOffline = TransportContext(agentPaired = true, agentReachable = false)
        assertEquals(PrintTransport.SYSTEM_PRINT, manager.preferred(pairedButOffline))

        val reachableButNotPaired = TransportContext(agentPaired = false, agentReachable = true)
        assertEquals(PrintTransport.SYSTEM_PRINT, manager.preferred(reachableButNotPaired))

        val default = TransportContext()
        assertEquals(listOf(PrintTransport.SYSTEM_PRINT), manager.available(default))
        assertEquals(PrintTransport.SYSTEM_PRINT, manager.plan(default).primary)
    }

    @Test
    fun cloudRelayRequiresAvailabilityAndInternet() {
        val cloudWithoutInternet = TransportContext(systemPrintAvailable = false, relayPaired = true, internetAvailable = false)
        assertFalse(manager.plan(cloudWithoutInternet).hasAny)
        assertNull(manager.preferred(cloudWithoutInternet))

        val cloudNotAvailable = TransportContext(systemPrintAvailable = false, relayPaired = false, internetAvailable = true)
        assertFalse(manager.plan(cloudNotAvailable).hasAny)

        val cloudReady = TransportContext(systemPrintAvailable = false, relayPaired = true, internetAvailable = true)
        assertEquals(PrintTransport.CLOUD_RELAY, manager.preferred(cloudReady))
        assertEquals(emptyList<PrintTransport>(), manager.plan(cloudReady).fallbacks)
    }

    @Test
    fun systemPrintCanBeDisabled() {
        val context = TransportContext(
            agentPaired = true,
            agentReachable = true,
            systemPrintAvailable = false,
        )
        val plan = manager.plan(context)
        assertEquals(PrintTransport.LAN_AGENT, plan.primary)
        assertTrue(plan.fallbacks.isEmpty())
        assertEquals(1, plan.available.size)
    }

    @Test
    fun noTransportAvailable() {
        val plan = manager.plan(TransportContext(systemPrintAvailable = false))
        assertNull(plan.primary)
        assertTrue(plan.fallbacks.isEmpty())
        assertFalse(plan.hasAny)
        assertNull(manager.preferred(TransportContext(systemPrintAvailable = false)))
    }

    @Test
    fun transportLabelsAreHumanReadable() {
        assertEquals("Shop PC agent", PrintTransport.LAN_AGENT.label)
        assertEquals("Android print service", PrintTransport.SYSTEM_PRINT.label)
        assertEquals("Cloud relay", PrintTransport.CLOUD_RELAY.label)
        assertTrue(PrintTransport.LAN_AGENT.description.contains("USB"))
    }
}
