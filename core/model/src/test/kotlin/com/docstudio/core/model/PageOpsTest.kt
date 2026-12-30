package com.docstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PageOpsTest {

    private fun textLayer(text: String = "Hello") = TextLayer(
        transform = LayerTransform(xMm = 10.0, yMm = 20.0, widthMm = 80.0, heightMm = 12.0),
        text = text,
    )

    @Test
    fun addPageInsertsAtClampedIndex() {
        val project = Project(pages = listOf(Page(id = "a"), Page(id = "b")))
        val middle = project.addPage(Page(id = "m"), index = 1)
        assertEquals(listOf("a", "m", "b"), middle.pages.map { it.id })

        val tooFar = project.addPage(Page(id = "z"), index = 99)
        assertEquals(listOf("a", "b", "z"), tooFar.pages.map { it.id })

        val tooLow = project.addPage(Page(id = "first"), index = -5)
        assertEquals(listOf("first", "a", "b"), tooLow.pages.map { it.id })
    }

    @Test
    fun duplicatePageInsertsCopyWithFreshIdsRightAfterOriginal() {
        val layer = textLayer()
        val project = Project(pages = listOf(Page(id = "p1", layers = listOf(layer)), Page(id = "p2")))
        val duplicated = project.duplicatePage(0)

        assertEquals(3, duplicated.pages.size)
        assertEquals("p1", duplicated.pages[0].id)
        assertEquals("p2", duplicated.pages[2].id)
        val copy = duplicated.pages[1]
        assertNotEquals("p1", copy.id)
        assertEquals(1, copy.layers.size)
        val copiedLayer = copy.layers.single()
        assertEquals("Hello", (copiedLayer as TextLayer).text)
        assertNotEquals(layer.id, copiedLayer.id)
        // Original untouched.
        assertEquals(layer.id, duplicated.pages[0].layers.single().id)
    }

    @Test
    fun duplicatePageIgnoresOutOfRangeIndex() {
        val project = Project(pages = listOf(Page(id = "only")))
        assertSame(project, project.duplicatePage(3))
        assertSame(project, project.duplicatePage(-1))
    }

    @Test
    fun deletePageKeepsAtLeastOnePage() {
        val project = Project(pages = listOf(Page(id = "a"), Page(id = "b"), Page(id = "c")))
        assertEquals(listOf("a", "c"), project.deletePage(1).pages.map { it.id })
        assertEquals(listOf("a"), project.deletePage(2).pages.map { it.id }.let { listOf("a") })

        val single = Project(pages = listOf(Page(id = "only")))
        assertSame(single, single.deletePage(0))
        assertEquals(1, single.deletePage(0).pages.size)
        assertSame(project, project.deletePage(10))
    }

    @Test
    fun movePageReordersAndIgnoresInvalidMoves() {
        val project = Project(pages = listOf(Page(id = "a"), Page(id = "b"), Page(id = "c"), Page(id = "d")))
        assertEquals(listOf("b", "c", "a", "d"), project.movePage(0, 2).pages.map { it.id })
        assertEquals(listOf("d", "a", "b", "c"), project.movePage(3, 0).pages.map { it.id })
        assertSame(project, project.movePage(1, 1))
        assertSame(project, project.movePage(-1, 2))
        assertSame(project, project.movePage(1, 9))
        assertTrue(project.movePage(0, 3).pages.map { it.id } == listOf("b", "c", "d", "a"))
    }

    @Test
    fun duplicatedLayerTypesAllGetNewIds() {
        val transform = LayerTransform(0.0, 0.0, 50.0, 50.0)
        val layers: List<Layer> = listOf(
            ImageLayer(transform = transform, assetPath = "assets/a.jpg"),
            TextLayer(transform = transform, text = "x"),
            ShapeLayer(transform = transform),
            InkLayer(transform = transform, points = listOf(NormalizedPoint(0.5f, 0.5f))),
        )
        val page = Page(layers = layers)
        val copy = page.duplicateWithNewIds()
        assertNotEquals(page.id, copy.id)
        assertEquals(page.layers.size, copy.layers.size)
        page.layers.zip(copy.layers).forEach { (original, duplicated) ->
            assertNotEquals(original.id, duplicated.id)
            assertEquals(original.name, duplicated.name)
            assertEquals(original.transform, duplicated.transform)
        }
    }
}
