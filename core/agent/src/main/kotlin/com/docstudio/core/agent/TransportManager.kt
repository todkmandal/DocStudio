package com.docstudio.core.agent

/** Ways a rendered PDF can reach a printer. */
enum class PrintTransport(val label: String, val description: String) {
    LAN_AGENT(
        label = "Shop PC agent",
        description = "Sends the PDF over Wi-Fi/hotspot to the DocStudio PC agent, which prints on a wired USB or shared printer.",
    ),
    SYSTEM_PRINT(
        label = "Android print service",
        description = "Uses Wi-Fi, IPP, Bluetooth or Save as PDF through Android's system print dialog.",
    ),
    CLOUD_RELAY(
        label = "Cloud relay",
        description = "Uploads the PDF through the DocStudio cloud relay to a shop PC paired with the shop's QR intake code, so printing works from another network.",
    ),
}

/** Snapshot of what is currently usable for printing. */
data class TransportContext(
    val agentPaired: Boolean = false,
    val agentReachable: Boolean = false,
    val systemPrintAvailable: Boolean = true,
    /** True when the app is paired with a relay shop (relay URL, shop id, intake code). */
    val relayPaired: Boolean = false,
    val internetAvailable: Boolean = false,
)

/** Ordered transports for one print job: primary first, then fallbacks. */
data class TransportPlan(
    val primary: PrintTransport?,
    val fallbacks: List<PrintTransport>,
    val available: List<PrintTransport>,
) {
    val hasAny: Boolean get() = available.isNotEmpty()
}

/**
 * Chooses the transport for a print job. DocStudio is LAN-first and cloud-free
 * by default:
 *  1. the paired PC agent on the local network (wired USB/shared printers),
 *  2. Android's system print service (Wi-Fi/IPP/Bluetooth/Save as PDF),
 *  3. the cloud relay, only when the shop relay pairing exists and internet works.
 */
class TransportManager {

    fun available(context: TransportContext): List<PrintTransport> = buildList {
        if (context.agentPaired && context.agentReachable) add(PrintTransport.LAN_AGENT)
        if (context.systemPrintAvailable) add(PrintTransport.SYSTEM_PRINT)
        if (context.relayPaired && context.internetAvailable) add(PrintTransport.CLOUD_RELAY)
    }

    fun plan(context: TransportContext): TransportPlan {
        val available = available(context)
        return TransportPlan(
            primary = available.firstOrNull(),
            fallbacks = available.drop(1),
            available = available,
        )
    }

    fun preferred(context: TransportContext): PrintTransport? = plan(context).primary
}
