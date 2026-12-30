package com.docstudio.core.model

import kotlinx.serialization.Serializable

/**
 * One physical page of a project. [layers] are ordered bottom-to-top.
 */
@Serializable
data class Page(
    val id: String = newDocumentId(),
    val size: PageSize = PageSize.A4,
    val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    val layers: List<Layer> = emptyList(),
)

/**
 * Root of the non-destructive document model: `Project -> Pages[] -> Layers[]`.
 *
 * This is the JSON blob persisted by the `projects` table. Expiry and other
 * metadata live in the database row, not in the document itself.
 */
@Serializable
data class Project(
    val id: String = newDocumentId(),
    val name: String = "Untitled document",
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val pages: List<Page> = listOf(Page()),
) {
    init {
        require(name.isNotBlank()) { "Project name must not be blank" }
        require(pages.isNotEmpty()) { "A project must contain at least one page" }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
