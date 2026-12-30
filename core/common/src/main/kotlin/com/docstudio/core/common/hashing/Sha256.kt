package com.docstudio.core.common.hashing

import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 helpers used for asset checksums and job idempotency. */
object Sha256 {
    private const val HEX_CHARS = "0123456789abcdef"

    fun hex(bytes: ByteArray): String =
        toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Consumes [input] completely (closing is the caller's responsibility). */
    fun hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return toHex(digest.digest())
    }

    private fun toHex(digest: ByteArray): String = buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            append(HEX_CHARS[value ushr 4])
            append(HEX_CHARS[value and 0x0F])
        }
    }
}
