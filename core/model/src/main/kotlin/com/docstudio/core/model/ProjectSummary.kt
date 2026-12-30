package com.docstudio.core.model

/**
 * Lightweight metadata for listing projects without loading their JSON blobs.
 * [expiresAtMillis] is refreshed on every edit (rolling 24 hour retention).
 */
data class ProjectSummary(
    val id: String,
    val name: String,
    val pageCount: Int,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val expiresAtMillis: Long,
    val thumbnailPath: String? = null,
) {
    fun isExpired(nowMillis: Long): Boolean = expiresAtMillis <= nowMillis

    fun remainingMillis(nowMillis: Long): Long =
        (expiresAtMillis - nowMillis).coerceAtLeast(0L)
}

/** Full project document together with its row metadata. */
data class ProjectDetails(
    val project: Project,
    val summary: ProjectSummary,
)
