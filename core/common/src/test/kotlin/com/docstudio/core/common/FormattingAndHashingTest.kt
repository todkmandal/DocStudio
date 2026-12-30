package com.docstudio.core.common

import com.docstudio.core.common.format.formatRemainingTime
import com.docstudio.core.common.hashing.Sha256
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class FormattingAndHashingTest {

    @Test
    fun `remaining time formats hours and minutes`() {
        assertEquals("0m", formatRemainingTime(0L))
        assertEquals("0m", formatRemainingTime(-500L))
        assertEquals("<1m", formatRemainingTime(30_000L))
        assertEquals("1m", formatRemainingTime(60_000L))
        assertEquals("59m", formatRemainingTime(59L * 60_000L + 59_000L))
        assertEquals("1h 0m", formatRemainingTime(60L * 60_000L))
        assertEquals("23h 59m", formatRemainingTime(24L * 60 * 60 * 1000 - 1_000L))
        assertEquals("24h 0m", formatRemainingTime(24L * 60 * 60 * 1000))
    }

    @Test
    fun `sha256 matches known test vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc".toByteArray()),
        )
    }

    @Test
    fun `sha256 stream matches byte array`() {
        val payload = ByteArray(200_000) { (it % 251).toByte() }
        assertEquals(
            Sha256.hex(payload),
            Sha256.hex(ByteArrayInputStream(payload)),
        )
    }

    @Test
    fun `sha256 of empty input is well known`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(ByteArray(0)),
        )
    }
}
