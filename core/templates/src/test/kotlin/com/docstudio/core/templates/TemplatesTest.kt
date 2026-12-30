package com.docstudio.core.templates

import com.docstudio.core.model.DocStudioJson
import com.docstudio.core.model.ImageLayer
import com.docstudio.core.model.LayerTransform
import com.docstudio.core.model.PageSize
import com.docstudio.core.model.Project
import com.docstudio.core.model.templateSlots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplatesTest {

    private fun assertInsidePage(slots: List<LayerTransform>, page: PageSize) {
        slots.forEach { slot ->
            assertTrue("x >= 0", slot.xMm >= -1e-6)
            assertTrue("y >= 0", slot.yMm >= -1e-6)
            assertTrue("right inside page", slot.xMm + slot.widthMm <= page.widthMm + 1e-6)
            assertTrue("bottom inside page", slot.yMm + slot.heightMm <= page.heightMm + 1e-6)
        }
    }

    private fun assertNoOverlap(slots: List<LayerTransform>) {
        for (i in slots.indices) {
            for (j in i + 1 until slots.size) {
                val a = slots[i]
                val b = slots[j]
                val separated = a.xMm + a.widthMm <= b.xMm + 1e-6 ||
                    b.xMm + b.widthMm <= a.xMm + 1e-6 ||
                    a.yMm + a.heightMm <= b.yMm + 1e-6 ||
                    b.yMm + b.heightMm <= a.yMm + 1e-6
                assertTrue("Slots $i and $j overlap", separated)
            }
        }
    }

    @Test
    fun passportSheetSlotCountsMatchStandardLayouts() {
        assertEquals(30, passportSheetCapacity(PhotoStandard.UK, SheetPaper.A4))
        assertEquals(15, passportSheetCapacity(PhotoStandard.US, SheetPaper.A4))
        assertEquals(15, passportSheetCapacity(PhotoStandard.INDIA_PASSPORT, SheetPaper.A4))
        assertEquals(9, passportSheetCapacity(PhotoStandard.CANADA, SheetPaper.A4))
        assertEquals(25, passportSheetCapacity(PhotoStandard.CHINA, SheetPaper.A4))
        assertEquals(16, passportSheetCapacity(PhotoStandard.UAE, SheetPaper.A4))
        assertEquals(12, passportSheetCapacity(PhotoStandard.UK, SheetPaper.A5))
        assertEquals(6, passportSheetCapacity(PhotoStandard.UK, SheetPaper.FOUR_BY_SIX))
        assertEquals(2, passportSheetCapacity(PhotoStandard.US, SheetPaper.FOUR_BY_SIX))
    }

    @Test
    fun everyStandardFitsMultipleTimesAndSlotsStayInsideThePaper() {
        PhotoStandard.entries.forEach { standard ->
            SheetPaper.entries.forEach { paper ->
                val slots = passportSheetSlots(standard, paper)
                assertTrue("${standard.name} should fit on ${paper.name}", slots.isNotEmpty())
                assertInsidePage(slots, paper.pageSize)
                assertNoOverlap(slots)
                slots.forEach { slot ->
                    assertEquals(standard.widthMm, slot.widthMm, 1e-9)
                    assertEquals(standard.heightMm, slot.heightMm, 1e-9)
                    assertEquals(0.0, slot.rotationDeg, 1e-9)
                }
            }
            assertTrue(passportSheetCapacity(standard, SheetPaper.A4) >= 6)
        }
    }

    @Test
    fun passportSlotsFillColumnByColumnAndRespectMaxCopies() {
        val paper = SheetPaper.A4
        val all = passportSheetSlots(PhotoStandard.UK, paper)
        assertEquals(30, all.size)
        // First six slots form the first column: same x, increasing y.
        val firstColumn = all.take(6)
        assertEquals(1, firstColumn.map { it.xMm }.distinct().size)
        assertEquals(firstColumn.map { it.yMm }.sorted(), firstColumn.map { it.yMm })

        val five = passportSheetSlots(PhotoStandard.UK, paper, maxCopies = 5)
        assertEquals(5, five.size)
        assertEquals(1, five.map { it.xMm }.distinct().size)
        assertEquals(all.take(5), five)

        assertTrue(passportSheetSlots(PhotoStandard.UK, paper, maxCopies = 0).isEmpty())
        assertEquals(all, passportSheetSlots(PhotoStandard.UK, paper, maxCopies = 999))
    }

    @Test
    fun passportSheetProjectHasGuideHeaderAndMarkedSlots() {
        val project = buildPassportSheetProject(PhotoStandard.UK, SheetPaper.A4)
        val page = project.pages.single()
        assertEquals(SheetPaper.A4.pageSize, page.size)
        assertTrue(project.name.contains("UK"))
        assertTrue(project.name.contains("35 × 45"))
        val slots = page.templateSlots()
        assertEquals(30, slots.size)
        assertEquals("Photo 1", slots.first().label)
        assertEquals("Photo 30", slots.last().label)
        assertEquals(30, slots.map { it.layerId }.distinct().size)
        assertTrue(page.layers.all { it.isTemplateGuide() })
        val cleaned = page.withoutTemplateGuides()
        assertTrue(cleaned.layers.isEmpty())
        assertTrue(cleaned.templateSlots().isEmpty())
    }

    @Test
    fun passportSheetNameIsStableInJson() {
        val project = buildPassportSheetProject(PhotoStandard.US, SheetPaper.FOUR_BY_SIX)
        val json = DocStudioJson.encodeToString(Project.serializer(), project)
        val decoded = DocStudioJson.decodeFromString(Project.serializer(), json)
        assertEquals(project, decoded)
        assertEquals(2, decoded.pages.single().templateSlots().size)
    }

    @Test
    fun idCardSheetHasTwoActualSizeFramesFrontThenBack() {
        listOf(PageSize.A4, PageSize.A5).forEach { paper ->
            val project = buildIdCardSheetProject(IdCardTemplate.AADHAAR, paper)
            val page = project.pages.single()
            assertEquals(paper, page.size)
            val slots = page.templateSlots()
            assertEquals(2, slots.size)
            assertEquals(listOf("Front", "Back"), slots.map { it.label })
            slots.forEach { slot ->
                assertEquals(ID_CARD_WIDTH_MM, slot.widthMm, 1e-9)
                assertEquals(ID_CARD_HEIGHT_MM, slot.heightMm, 1e-9)
                assertTrue(slot.transform.xMm >= 0.0 && slot.transform.xMm + slot.widthMm <= paper.widthMm)
                assertTrue(slot.transform.yMm >= 0.0 && slot.transform.yMm + slot.heightMm <= paper.heightMm)
            }
            assertTrue("Front frame above back frame", slots[0].transform.yMm + slots[0].heightMm < slots[1].transform.yMm)
            assertInsidePage(slots.map { it.transform }, paper)
            assertNoOverlap(slots.map { it.transform })
            assertTrue(project.name.contains("Aadhaar"))
            assertTrue(page.layers.all { it.isTemplateGuide() })
            assertTrue(page.withoutTemplateGuides().layers.isEmpty())
        }
        val pan = buildIdCardSheetProject(IdCardTemplate.PAN)
        assertTrue(pan.name.contains("PAN"))
        assertTrue(pan.pages.single().templateSlots().isNotEmpty())
    }

    @Test
    fun qrPosterProjectContainsQrImageTitleAndFitsPage() {
        val content = QrPosterContent(
            title = "Sharma Cyber Café",
            subtitle = "Scan for UPI payment",
            caption = "Scan to pay",
            footer = "Shop 4, Main Market · 98765 43210",
            qrAssetPath = "assets/qr-123.png",
        )
        val project = buildQrPosterProject(projectId = "pid-1", content = content)
        assertEquals("pid-1", project.id)
        assertEquals("Sharma Cyber Café", project.name)
        val page = project.pages.single()
        assertEquals(PageSize.A4, page.size)
        assertTrue(page.templateSlots().isEmpty())
        val image = page.layers.filterIsInstance<ImageLayer>().single()
        assertEquals("assets/qr-123.png", image.assetPath)
        assertEquals(image.transform.widthMm, image.transform.heightMm, 1e-9)
        val texts = page.layers.filterIsInstance<com.docstudio.core.model.TextLayer>()
        assertTrue(texts.any { it.text == "Sharma Cyber Café" && it.bold })
        assertTrue(texts.any { it.text == "Scan for UPI payment" })
        assertTrue(texts.any { it.text == "Scan to pay" })
        assertTrue(texts.any { it.text.contains("Main Market") })
        page.layers.forEach { layer ->
            val t = layer.transform
            assertTrue("${layer.name} inside page width", t.xMm >= -1e-6 && t.xMm + t.widthMm <= page.size.widthMm + 1e-6)
            assertTrue("${layer.name} inside page height", t.yMm >= -1e-6 && t.yMm + t.heightMm <= page.size.heightMm + 1e-6)
        }
    }

    @Test
    fun qrPosterRoundTripsThroughJsonAndNeedsQrAsset() {
        val project = buildQrPosterProject(
            projectId = "pid-2",
            content = QrPosterContent(title = "Pay here", qrAssetPath = "assets/qr.png"),
        )
        val json = DocStudioJson.encodeToString(Project.serializer(), project)
        val decoded = DocStudioJson.decodeFromString(Project.serializer(), json)
        assertEquals(project, decoded)
        assertNotNull(decoded.pages.single().layers.firstOrNull { it is ImageLayer })

        var threw = false
        try {
            buildQrPosterProject("pid-3", QrPosterContent(title = "x", qrAssetPath = "  "))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun guidePrefixDistinguishesTemplateLayersFromUserLayers() {
        val poster = buildQrPosterProject(
            projectId = "pid-4",
            content = QrPosterContent(title = "Title", qrAssetPath = "assets/qr.png"),
        )
        assertTrue(poster.pages.single().layers.none { it.isTemplateGuide() })
        val sheet = buildPassportSheetProject(PhotoStandard.CANADA, SheetPaper.A4)
        assertTrue(sheet.pages.single().layers.all { it.isTemplateGuide() })
        assertEquals("53.98", formatMm(53.98))
        assertEquals("35", formatMm(35.0))
        assertEquals("85.6", formatMm(85.6))
    }

    @Test
    fun passportCatalogCoversAllCountriesWithOfficialPreviewFields() {
        val all = PassportStandardCatalog.all
        assertTrue("Catalog should cover all countries (got ${all.size})", all.size >= 240)
        assertEquals("Country codes must be unique", all.size, all.map { it.countryCode }.distinct().size)
        listOf("IN", "US", "GB", "CA", "AU", "CN", "JP", "AE", "BR", "ZA", "ZW").forEach { code ->
            assertNotNull("Missing country $code", PassportStandardCatalog.byCountryCode(code))
        }
        assertEquals("IN", PassportStandardCatalog.default.countryCode)
        assertEquals("GB", PassportStandardCatalog.byCountryCode("gb")?.countryCode)
        assertEquals(PassportStandardCatalog.byCountryCode("US"), PassportStandardCatalog.byId("US-us"))
        // Sorted by country name for the picker.
        assertEquals(all.map { it.countryName.lowercase() }.sorted(), all.map { it.countryName.lowercase() })
        all.forEach { standard ->
            assertTrue(standard.id.isNotBlank())
            assertTrue("${standard.id} name", standard.countryName.isNotBlank())
            assertTrue("${standard.id} width", standard.widthMm in 20.0..70.0)
            assertTrue("${standard.id} height", standard.heightMm in 20.0..90.0)
            assertTrue("${standard.id} head min", standard.headMinMm > 0.0)
            assertTrue("${standard.id} head range", standard.headMaxMm >= standard.headMinMm)
            assertTrue("${standard.id} head fits", standard.headMaxMm <= standard.heightMm)
            assertTrue("${standard.id} official note", standard.officialNote.isNotBlank())
            assertTrue("${standard.id} source name", standard.officialSourceName.isNotBlank())
            assertTrue("${standard.id} source url", standard.officialSourceUrl.startsWith("https://"))
            assertTrue("${standard.id} head note", standard.headNote.isNotBlank())
            assertTrue("${standard.id} background note", standard.backgroundNote.isNotBlank())
            assertTrue("${standard.id} aspect", standard.aspectRatio in 0.3f..1.8f)
            assertTrue("${standard.id} head min fraction", standard.headMinFraction in 0.0f..1.0f)
            assertTrue("${standard.id} head max fraction", standard.headMaxFraction in standard.headMinFraction..1.0f)
            assertTrue("${standard.id} sheet hint", standard.sheetHint.contains("Print at 100%"))
        }
        assertTrue(PassportStandardCatalog.search("japan").any { it.countryCode == "JP" })
        assertTrue(PassportStandardCatalog.search("IN").any { it.countryCode == "IN" })
        assertEquals(all, PassportStandardCatalog.search("  "))
    }

    @Test
    fun everyCatalogStandardFitsA4AndBuildsACustomSheetProject() {
        val custom = SheetSize.custom(120.0, 180.0)
        PassportStandardCatalog.all.forEach { standard ->
            val slots = passportSheetSlots(standard, SheetPaper.A4)
            assertTrue("${standard.id} should fit on A4", slots.isNotEmpty())
            assertInsidePage(slots, PageSize.A4)
            assertNoOverlap(slots)
            slots.forEach { slot ->
                assertEquals(standard.widthMm, slot.widthMm, 1e-9)
                assertEquals(standard.heightMm, slot.heightMm, 1e-9)
            }
            assertEquals(slots.size, passportSheetCapacity(standard, SheetPaper.A4))
            val project = buildPassportSheetProject(standard, custom)
            val page = project.pages.single()
            assertEquals(custom.pageSize, page.size)
            val customSlots = page.templateSlots()
            assertTrue("${standard.id} should fit on 120 × 180 mm", customSlots.isNotEmpty())
            assertEquals(passportSheetSlots(standard, custom).size, customSlots.size)
            assertInsidePage(customSlots.map { it.transform }, custom.pageSize)
            assertNoOverlap(customSlots.map { it.transform })
            assertTrue(page.layers.all { it.isTemplateGuide() })
            assertTrue(project.name.contains(standard.countryName))
        }
    }

    @Test
    fun customSheetSizeIsHonouredBySheetsAndCapacity() {
        val sheet = SheetSize.custom(105.0, 148.0)
        assertTrue(sheet.isCustom)
        val india = PassportStandardCatalog.byCountryCode("IN")!!
        val slots = passportSheetSlots(india, sheet)
        assertTrue(slots.isNotEmpty())
        assertInsidePage(slots, sheet.pageSize)
        assertNoOverlap(slots)
        assertEquals(slots.size, passportSheetCapacity(india, sheet))

        val project = buildPassportSheetProject(india, sheet)
        val page = project.pages.single()
        assertEquals(sheet.pageSize, page.size)
        assertEquals(slots.size, page.templateSlots().size)
        assertEquals("Photo 1", page.templateSlots().first().label)

        val legacy = buildPassportSheetProject(PhotoStandard.UK, sheet)
        val legacyPage = legacy.pages.single()
        assertEquals(sheet.pageSize, legacyPage.size)
        assertEquals(passportSheetSlots(PhotoStandard.UK, sheet).size, legacyPage.templateSlots().size)
        assertEquals(passportSheetSlots(india, SheetPaper.A5), passportSheetSlots(india, SheetPaper.A5.toSheetSize()))

        // A sheet too small for the photo keeps the page size and shows a warning guide instead of frames.
        val tiny = SheetSize.custom(40.0, 40.0)
        val tinyProject = buildPassportSheetProject(india, tiny)
        val tinyPage = tinyProject.pages.single()
        assertEquals(tiny.pageSize, tinyPage.size)
        assertTrue(tinyPage.templateSlots().isEmpty())
        assertTrue(tinyPage.layers.isNotEmpty())

        var threw = false
        try {
            SheetSize.custom(10.0, 100.0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
