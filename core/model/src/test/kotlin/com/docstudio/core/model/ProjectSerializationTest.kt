package com.docstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSerializationTest {

    private fun sampleProject(): Project {
        val image = ImageLayer(
            id = "image-1",
            name = "Aadhaar front",
            transform = LayerTransform(xMm = 12.0, yMm = 20.0, widthMm = 85.6, heightMm = 53.98),
            assetPath = "assets/aadhaar.jpg",
            crop = CropRect(left = 0.05f, top = 0.1f, right = 0.95f, bottom = 0.9f),
            adjustments = ImageAdjustments(brightness = 0.1f, contrast = 0.2f, sharpness = 0.3f),
            opacity = 0.95f,
        )
        val text = TextLayer(
            id = "text-1",
            name = "Heading",
            transform = LayerTransform(xMm = 10.0, yMm = 10.0, widthMm = 120.0, heightMm = 15.0),
            text = "नमस्ते DocStudio",
            fontSizePt = 18f,
            bold = true,
            alignment = TextAlignment.CENTER,
        )
        val shape = ShapeLayer(
            id = "shape-1",
            name = "Divider",
            transform = LayerTransform(xMm = 10.0, yMm = 30.0, widthMm = 190.0, heightMm = 0.5),
            shape = ShapeKind.LINE,
            fillColorArgb = null,
            strokeColorArgb = 0xFF1F5AD6.toInt(),
            strokeWidthMm = 0.4,
        )
        val page = Page(
            id = "page-1",
            size = PageSize.A4,
            layers = listOf(shape, image, text),
        )
        return Project(id = "project-1", name = "Print job", pages = listOf(page))
    }

    @Test
    fun `project round trips through json with all layer kinds`() {
        val original = sampleProject()

        val json = DocStudioJson.encodeToString(Project.serializer(), original)
        val decoded = DocStudioJson.decodeFromString(Project.serializer(), json)

        assertEquals(original, decoded)
        assertTrue(json.contains("\"type\":\"image\""))
        assertTrue(json.contains("\"type\":\"text\""))
        assertTrue(json.contains("\"type\":\"shape\""))
    }

    @Test
    fun `unknown keys are ignored so newer documents stay readable`() {
        val json = """
            {
              "id": "project-1",
              "name": "Future doc",
              "schemaVersion": 1,
              "unknownTopLevel": {"nested": true},
              "pages": [
                {
                  "id": "page-1",
                  "size": {"widthMm": 210.0, "heightMm": 297.0},
                  "backgroundColorArgb": -1,
                  "layers": [],
                  "futurePageField": 42
                }
              ]
            }
        """.trimIndent()

        val decoded = DocStudioJson.decodeFromString(Project.serializer(), json)

        assertEquals("project-1", decoded.id)
        assertEquals(1, decoded.pages.size)
        assertEquals(PageSize.A4, decoded.pages.single().size)
    }

    @Test
    fun `defaults are encoded so blobs are self describing`() {
        val project = Project(id = "p", name = "Blank")

        val json = DocStudioJson.encodeToString(Project.serializer(), project)

        assertTrue(json.contains("\"schemaVersion\":1"))
        assertTrue(json.contains("\"pageCount\"") || json.contains("\"pages\""))
    }

    @Test
    fun `blank project names are rejected`() {
        val error = runCatching { Project(name = "  ") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `project requires at least one page`() {
        val error = runCatching { Project(name = "Empty", pages = emptyList()) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `new project gets unique ids`() {
        val first = Project()
        val second = Project()

        assertFalse(first.id == second.id)
        assertFalse(first.pages.single().id == second.pages.single().id)
    }
}
