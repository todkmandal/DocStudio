package com.docstudio.core.common.time

/** Abstraction over the system clock so expiry logic stays testable. */
fun interface TimeProvider {
    fun nowMillis(): Long
}

/** Default [TimeProvider] backed by [System.currentTimeMillis]. */
object SystemTimeProvider : TimeProvider {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
