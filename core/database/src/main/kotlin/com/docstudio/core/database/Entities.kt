package com.docstudio.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persisted project row. The full document is stored as a JSON blob
 * ([documentJson]) while list screens query only the metadata columns.
 * [expiresAtMillis] drives the 24 hour auto-delete policy.
 */
@Entity(
    tableName = "projects",
    indices = [Index(value = ["expiresAtMillis"])],
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val expiresAtMillis: Long,
    val pageCount: Int,
    val thumbnailPath: String?,
    val documentJson: String,
)

/** Projection used by the home list so large JSON blobs are never loaded. */
data class ProjectSummaryRow(
    val id: String,
    val name: String,
    val pageCount: Int,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val expiresAtMillis: Long,
    val thumbnailPath: String?,
)
