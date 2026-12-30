package com.docstudio.core.model

import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Shared JSON configuration for project documents.
 *
 * Unknown keys are ignored so that documents written by newer app versions
 * remain readable, and defaults are encoded so that blobs are self-describing.
 */
val DocStudioJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Generates a new unique id for documents, pages and layers. */
fun newDocumentId(): String = UUID.randomUUID().toString()

/**
 * Retention rules. DocStudio is local-first: user content (projects, imported
 * assets, exports and relay jobs) is removed automatically after 24 hours.
 */
object Retention {
    const val TTL_HOURS: Long = 24L
    const val TTL_MILLIS: Long = TTL_HOURS * 60L * 60L * 1000L

    fun expiresAt(updatedAtMillis: Long, ttlMillis: Long = TTL_MILLIS): Long =
        updatedAtMillis + ttlMillis
}
