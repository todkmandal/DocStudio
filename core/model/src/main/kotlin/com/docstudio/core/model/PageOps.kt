package com.docstudio.core.model

/**
 * Page-level operations for multi-page projects (insert, duplicate, delete,
 * reorder). All functions are pure and return a new [Project]; invalid indices
 * leave the project unchanged so callers can safely use them from undoable
 * editor actions.
 */

/** Returns this layer with its id replaced; used when duplicating pages. */
fun Layer.withId(id: String): Layer = when (this) {
    is ImageLayer -> copy(id = id)
    is TextLayer -> copy(id = id)
    is ShapeLayer -> copy(id = id)
    is InkLayer -> copy(id = id)
}

/**
 * Deep copy of the page with fresh page and layer ids. Layer content (asset
 * references, transforms, adjustments) is shared unchanged.
 */
fun Page.duplicateWithNewIds(): Page = copy(
    id = newDocumentId(),
    layers = layers.map { it.withId(newDocumentId()) },
)

/** Inserts [page] at [index] (default: append), clamped to `0..pages.size`. */
fun Project.addPage(page: Page = Page(), index: Int? = null): Project {
    val target = (index ?: pages.size).coerceIn(0, pages.size)
    val updated = pages.toMutableList()
    updated.add(target, page)
    return copy(pages = updated)
}

/** Inserts a copy of the page at [index] with fresh ids directly after it. */
fun Project.duplicatePage(index: Int): Project {
    if (index !in pages.indices) return this
    return addPage(pages[index].duplicateWithNewIds(), index + 1)
}

/** Removes the page at [index]. A project always keeps at least one page. */
fun Project.deletePage(index: Int): Project {
    if (index !in pages.indices || pages.size <= 1) return this
    val updated = pages.toMutableList()
    updated.removeAt(index)
    return copy(pages = updated)
}

/** Moves the page at [fromIndex] so that it ends up at [toIndex]. */
fun Project.movePage(fromIndex: Int, toIndex: Int): Project {
    if (fromIndex !in pages.indices || toIndex !in pages.indices || fromIndex == toIndex) return this
    val updated = pages.toMutableList()
    val page = updated.removeAt(fromIndex)
    updated.add(toIndex, page)
    return copy(pages = updated)
}
