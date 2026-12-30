package com.docstudio.core.files

import com.docstudio.core.common.time.TimeProvider
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.model.Project
import com.docstudio.core.model.ProjectDetails
import com.docstudio.core.model.ProjectSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExpiryCleanerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val dayMillis = 24L * 60 * 60 * 1000

    @Test
    fun `cleanup removes expired project files and old orphan folders`() = runTest {
        val files = LocalProjectFiles(tempFolder.newFolder("root"))
        val expiredAssets = files.assetsDir("expired-project").apply { mkdirs() }
        File(expiredAssets, "a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val activeAssets = files.assetsDir("active-project").apply { mkdirs() }
        File(activeAssets, "keep.jpg").writeBytes(byteArrayOf(4, 5, 6))

        val staleOrphanDir = files.projectDir("old-orphan").apply { mkdirs() }
        files.assetsDir("old-orphan").mkdirs()
        staleOrphanDir.setLastModified(now - dayMillis - 60_000)
        val freshOrphanDir = files.projectDir("fresh-orphan").apply { mkdirs() }
        freshOrphanDir.setLastModified(now)

        val oldExport = File(files.exportsDir().apply { mkdirs() }, "old.pdf").apply { writeText("old") }
        oldExport.setLastModified(now - dayMillis - 60_000)
        val freshExport = File(files.exportsDir(), "fresh.pdf").apply { writeText("fresh") }
        freshExport.setLastModified(now)
        val staleStagingFile = File(files.stagingDir().apply { mkdirs() }, "capture.jpg").apply { writeText("x") }
        staleStagingFile.setLastModified(now - dayMillis - 60_000)
        val freshStagingFile = File(files.stagingDir(), "new.jpg").apply { writeText("y") }
        freshStagingFile.setLastModified(now)

        val repository = FakeProjectRepository(
            expiredIds = listOf("expired-project"),
            activeIds = setOf("active-project"),
        )
        val cleaner = ExpiryCleaner(repository, files, TimeProvider { now })

        val result = cleaner.runCleanup()

        assertEquals(
            CleanupResult(expiredProjects = 1, orphanProjectDirs = 1, oldExports = 1, staleStaging = 1),
            result,
        )
        assertEquals(now, repository.lastCleanupNowMillis)
        assertFalse(files.projectDir("expired-project").exists())
        assertTrue(File(activeAssets, "keep.jpg").exists())
        assertFalse(staleOrphanDir.exists())
        assertTrue(freshOrphanDir.exists())
        assertFalse(oldExport.exists())
        assertTrue(freshExport.exists())
        assertFalse(staleStagingFile.exists())
        assertTrue(freshStagingFile.exists())
    }

    private class FakeProjectRepository(
        private val expiredIds: List<String>,
        private val activeIds: Set<String>,
    ) : ProjectRepository {
        var lastCleanupNowMillis: Long? = null

        override fun observeProjects(): Flow<List<ProjectSummary>> = flowOf(emptyList())

        override fun observeProject(id: String): Flow<ProjectDetails?> = flowOf(null)

        override suspend fun getProject(id: String): ProjectDetails? = null

        override suspend fun createProject(name: String): ProjectDetails = error("Not used in test")

        override suspend fun saveProject(project: Project): ProjectDetails = error("Not used in test")

        override suspend fun renameProject(id: String, name: String): ProjectDetails? = null

        override suspend fun deleteProject(id: String) = Unit

        override suspend fun deleteExpired(nowMillis: Long): List<String> {
            lastCleanupNowMillis = nowMillis
            return expiredIds
        }

        override suspend fun existingProjectIds(): Set<String> = activeIds
    }
}
