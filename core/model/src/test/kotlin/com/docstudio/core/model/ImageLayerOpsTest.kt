package com.docstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageLayerOpsTest {

    private fun imageLayer(
        transform: LayerTransform = LayerTransform(10.0, 20.0, 100.0, 50.0),
        crop: CropRect = CropRect.FULL,
        perspective: PerspectiveQuad? = null,
    ) = ImageLayer(
        transform = transform,
        assetPath = "assets/photo.jpg",
        crop = crop,
        perspective = perspective,
    )

    @Test
    fun rotateClockwiseSwapsLayerDimensionsAroundCentre() {
        val rotated = imageLayer().rotateSource(1)
        assertEquals(90, rotated.sourceRotationDeg)
        assertEquals(LayerTransform(35.0, -5.0, 50.0, 100.0), rotated.transform)
        assertEquals(CropRect.FULL, rotated.crop)
    }

    @Test
    fun rotateTwiceKeepsDimensionsAndMirrorsCrop() {
        val crop = CropRect(left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.9f)
        val rotated = imageLayer(crop = crop).rotateSource(2)
        assertEquals(180, rotated.sourceRotationDeg)
        assertEquals(100.0, rotated.transform.widthMm, 1e-9)
        assertEquals(50.0, rotated.transform.heightMm, 1e-9)
        assertEquals(0.3f, rotated.crop.left, 1e-5f)
        assertEquals(0.1f, rotated.crop.top, 1e-5f)
        assertEquals(0.9f, rotated.crop.right, 1e-5f)
        assertEquals(0.8f, rotated.crop.bottom, 1e-5f)
    }

    @Test
    fun rotateClockwiseMapsCropIntoNewOrientation() {
        val crop = CropRect(left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.9f)
        val rotated = imageLayer(crop = crop).rotateSource(1)
        assertEquals(0.1f, rotated.crop.left, 1e-5f)
        assertEquals(0.1f, rotated.crop.top, 1e-5f)
        assertEquals(0.8f, rotated.crop.right, 1e-5f)
        assertEquals(0.7f, rotated.crop.bottom, 1e-5f)
    }

    @Test
    fun rotateCounterClockwiseIsInverseOfClockwise() {
        val crop = CropRect(left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.9f)
        val quad = PerspectiveQuad(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.9f, 0.2f),
            bottomRight = NormalizedPoint(0.8f, 0.9f),
            bottomLeft = NormalizedPoint(0.2f, 0.8f),
        )
        val rotated = imageLayer(crop = crop, perspective = quad).rotateSource(1).rotateSource(-1)
        assertEquals(0, rotated.sourceRotationDeg)
        assertEquals(crop.left, rotated.crop.left, 1e-5f)
        assertEquals(crop.top, rotated.crop.top, 1e-5f)
        assertEquals(crop.right, rotated.crop.right, 1e-5f)
        assertEquals(crop.bottom, rotated.crop.bottom, 1e-5f)
        assertEquals(quad.topLeft.x, rotated.perspective!!.topLeft.x, 1e-5f)
        assertEquals(quad.bottomRight.y, rotated.perspective!!.bottomRight.y, 1e-5f)
    }

    @Test
    fun perspectiveQuadRotatesCornerOrder() {
        val quad = PerspectiveQuad(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.9f, 0.1f),
            bottomRight = NormalizedPoint(0.9f, 0.8f),
            bottomLeft = NormalizedPoint(0.2f, 0.9f),
        )
        val rotated = imageLayer(perspective = quad).rotateSource(1).perspective!!
        assertEquals(0.1f, rotated.topLeft.x, 1e-5f)
        assertEquals(0.2f, rotated.topLeft.y, 1e-5f)
        assertEquals(0.9f, rotated.topRight.x, 1e-5f)
        assertEquals(0.1f, rotated.topRight.y, 1e-5f)
        assertEquals(0.9f, rotated.bottomRight.x, 1e-5f)
        assertEquals(0.9f, rotated.bottomRight.y, 1e-5f)
        assertEquals(0.2f, rotated.bottomLeft.x, 1e-5f)
        assertEquals(0.9f, rotated.bottomLeft.y, 1e-5f)
    }

    @Test
    fun identityQuadAndDefaultAdjustmentsAreDetected() {
        assertTrue(PerspectiveQuad().isIdentity)
        assertFalse(imageLayer(perspective = PerspectiveQuad(topLeft = NormalizedPoint(0.1f, 0f))).perspective!!.isIdentity)
        assertTrue(ImageAdjustments().isDefault)
        assertFalse(ImageAdjustments(brightness = 0.2f).isDefault)
    }

    @Test
    fun localToPageMapsCornersForUnrotatedAndRotatedLayers() {
        val transform = LayerTransform(10.0, 20.0, 100.0, 50.0)
        assertEquals(PagePoint(10.0, 20.0), transform.localToPage(0.0, 0.0))
        assertEquals(PagePoint(110.0, 70.0), transform.localToPage(1.0, 1.0))
        assertEquals(PagePoint(60.0, 45.0), transform.localToPage(0.5, 0.5))

        val rotated = LayerTransform(10.0, 20.0, 100.0, 50.0, rotationDeg = 90.0)
        val corner = rotated.localToPage(0.0, 0.0)
        assertEquals(85.0, corner.xMm, 1e-6)
        assertEquals(-5.0, corner.yMm, 1e-6)
        assertTrue(rotated.containsPagePoint(60.0, 45.0))
        assertFalse(rotated.containsPagePoint(5.0, 20.0))

        val (fx, fy) = rotated.pageToLocal(corner.xMm, corner.yMm)
        assertEquals(0.0, fx, 1e-6)
        assertEquals(0.0, fy, 1e-6)
    }

    @Test
    fun updatePageAndUpdateLayerOnlyTouchTargets() {
        val first = TextLayer(transform = LayerTransform(1.0, 1.0, 30.0, 10.0), text = "A")
        val second = TextLayer(transform = LayerTransform(1.0, 20.0, 30.0, 10.0), text = "B")
        val project = Project(pages = listOf(Page(layers = listOf(first, second))))
        val updated = project.updatePage(0) { page ->
            page.updateLayer(first.copy(text = "Changed"))
        }
        assertEquals("Changed", (updated.pages[0].layers[0] as TextLayer).text)
        assertEquals("B", (updated.pages[0].layers[1] as TextLayer).text)
        assertEquals(project.pages[0], project.updatePage(5) { it.copy(backgroundColorArgb = 0) }.pages[0])
    }

    @Test
    fun inkAndExtendedImageLayersRoundTrip() {
        val ink = InkLayer(
            transform = LayerTransform(5.0, 5.0, 40.0, 20.0),
            points = listOf(NormalizedPoint(0f, 0.5f), NormalizedPoint(1f, 0.5f)),
        )
        val image = imageLayer().copy(
            sourceRotationDeg = 270,
            perspective = PerspectiveQuad(topLeft = NormalizedPoint(0.05f, 0.05f)),
            removeBackground = true,
            backgroundColorArgb = 0xFF00FF00.toInt(),
            backgroundTolerance = 0.2f,
        )
        val project = Project(pages = listOf(Page(layers = listOf(image, ink))))
        val json = DocStudioJson.encodeToString(Project.serializer(), project)
        val decoded = DocStudioJson.decodeFromString(Project.serializer(), json)
        assertEquals(project, decoded)
        assertEquals(ink, decoded.pages[0].layers[1])
    }

    @Test
    fun legacyImageJsonWithoutNewFieldsUsesDefaults() {
        val legacy = """
            {
              "pages": [{
                "id": "p1",
                "size": { "widthMm": 210.0, "heightMm": 297.0 },
                "backgroundColorArgb": -1,
                "layers": [{
                  "type": "image",
                  "id": "l1",
                  "name": "Photo",
                  "visible": true,
                  "locked": false,
                  "opacity": 1.0,
                  "transform": { "xMm": 0.0, "yMm": 0.0, "widthMm": 100.0, "heightMm": 80.0, "rotationDeg": 0.0 },
                  "assetPath": "assets/a.jpg"
                }]
              }],
              "id": "doc1",
              "name": "Legacy",
              "schemaVersion": 1
            }
        """.trimIndent()
        val project = DocStudioJson.decodeFromString(Project.serializer(), legacy)
        val layer = project.pages[0].layers.single() as ImageLayer
        assertEquals(0, layer.sourceRotationDeg)
        assertEquals(null, layer.perspective)
        assertEquals(CropRect.FULL, layer.crop)
        assertFalse(layer.removeBackground)
        assertEquals(ImageAdjustments(), layer.adjustments)
    }
}
