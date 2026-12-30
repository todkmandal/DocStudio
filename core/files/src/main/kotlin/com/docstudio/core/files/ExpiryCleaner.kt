package com.docstudio.core.files

import com.docstudio.core.common.time.TimeProvider
import com.docstudio.core.database.ProjectRepository
import com.docstudio.core.model.Retention
import javax.inject.Inject
import javax.inject.Singleton

/** Summary of one cleanup pass. */
data class CleanupResult(
    val expiredProjects: Int,
    val orphanProjectDirs: Int,
    val oldExports: Int = 0,
    val staleStaging: Int = 0,
)

/**
 * Enforces the 24 hour auto-delete policy on the device: expired project rows
 * and their files are removed, orphaned folders left behind by crashes are
 * swept once they are older than the retention window, and exports / staging
 * files older than the retention window are deleted.
 */
@Singleton
class ExpiryCleaner @Inject constructor(
    private val projectRepository: ProjectRepository,
    private val projectFiles: ProjectFiles,
    private val timeProvider: TimeProvider,
) {
    suspend fun runCleanup(nowMillis: Long = timeProvider.nowMillis()): CleanupResult {
        val expiredIds = projectRepository.deleteExpired(nowMillis)
        expiredIds.forEach { projectId -> projectFiles.deleteProjectFiles(projectId) }

        val activeIds = projectRepository.existingProjectIds()
        val cutoff = nowMillis - Retention.TTL_MILLIS
        val purgedOrphans = projectFiles.purgeOrphanProjectDirs(activeIds, cutoff)
        val oldExports = projectFiles.purgeOldExports(cutoff)
        val staleStaging = projectFiles.purgeStaging(cutoff)

        return CleanupResult(
            expiredProjects = expiredIds.size,
            orphanProjectDirs = purgedOrphans,
            oldExports = oldExports,
            staleStaging = staleStaging,
        )
    }
}
