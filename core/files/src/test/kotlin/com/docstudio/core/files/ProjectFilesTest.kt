package com.docstudio.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectFilesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolveAsset keeps files inside the project directory`() {
        val files = LocalProjectFiles(tempFolder.newFolder("root"))

        val resolved = files.resolveAsset("project-1", "assets/photo.jpg")
        assertTrue(resolved.path.endsWith("assets${File.separator}photo.jpg"))

        assertTrue(runCatching { files.resolveAsset("project-1", "../project-2/secret.jpg") }.isFailure)
        assertTrue(runCatching { files.resolveAsset("project-1", "../../outside.txt") }.isFailure)
        assertTrue(runCatching { files.resolveAsset("..", "anything") }.isFailure)
        assertTrue(runCatching { files.resolveAsset("a/b", "anything") }.isFailure)
    }

    @Test
    fun `deleteProjectFiles removes nested files`() {
        val files = LocalProjectFiles(tempFolder.newFolder("root"))
        val asset = File(files.assetsDir("project-1").apply { mkdirs() }, "doc.pdf")
        asset.writeText("content")

        assertTrue(files.deleteProjectFiles("project-1"))
        assertTrue(!files.projectDir("project-1").exists())
    }

    @Test
    fun `sanitizeFileName strips directories and unsafe characters`() {
        assertEquals("photo.jpg", sanitizeFileName("../../etc/photo.jpg"))
        assertEquals("C:\\Users\\a\\scan.png".substringAfterLast('\\'), sanitizeFileName("C:\\Users\\a\\scan.png"))
        assertEquals("my_file_.png", sanitizeFileName("my:file?.png"))
        assertEquals("file", sanitizeFileName("   "))
        assertEquals("file", sanitizeFileName("..."))
        assertEquals("report 2026 _final_.pdf", sanitizeFileName("report 2026 (final).pdf"))
        assertEquals(80, sanitizeFileName("a".repeat(200)).length)
    }
}
