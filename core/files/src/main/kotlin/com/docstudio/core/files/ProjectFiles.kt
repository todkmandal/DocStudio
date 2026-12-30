package com.docstudio.core.files

import java.io.File

const val THUMBNAIL_FILE_NAME: String = "thumb.jpg"
const val ASSETS_DIR_NAME: String = "assets"

/**
 * Layout of per-project files on disk:
 *
 * ```
 * <root>/projects/<projectId>/assets/<uuid>-<name>   original and imported assets
 * <root>/projects/<projectId>/thumb.jpg              cached home thumbnail
 * <root>/staging/                                    temporary imports
 * <root>/exports/                                    temporary exports (24h TTL)
 * ```
 *
 * Deleting a project is a single recursive delete of its directory.
 */
interface ProjectFiles {
    fun rootDir(): File
    fun projectDir(projectId: String): File
    fun assetsDir(projectId: String): File
    fun stagingDir(): File
    fun exportsDir(): File
    fun thumbnailFile(projectId: String): File

    /** Resolves [relativePath] inside the project directory, rejecting traversal. */
    fun resolveAsset(projectId: String, relativePath: String): File

    fun deleteProjectFiles(projectId: String): Boolean

    /**
     * Removes project directories that no longer exist in the database and
     * have not been modified since [olderThanMillis].
     */
    fun purgeOrphanProjectDirs(activeProjectIds: Set<String>, olderThanMillis: Long): Int

    /** Deletes files in the exports directory last modified at or before [olderThanMillis]. */
    fun purgeOldExports(olderThanMillis: Long): Int

    /** Deletes leftover camera/import staging files last modified at or before [olderThanMillis]. */
    fun purgeStaging(olderThanMillis: Long): Int
}

class LocalProjectFiles(rootDir: File) : ProjectFiles {
    private val root: File = rootDir
    private val projectsDir = File(root, "projects")
    private val staging = File(root, "staging")
    private val exports = File(root, "exports")

    override fun rootDir(): File = root

    override fun projectDir(projectId: String): File {
        require(projectId.isNotBlank() && projectId.none { it == '/' || it == '\\' }) {
            "Invalid project id: $projectId"
        }
        val dir = File(projectsDir, projectId)
        require(dir.canonicalFile.parentFile == projectsDir.canonicalFile) {
            "Project id escapes storage root: $projectId"
        }
        return dir
    }

    override fun assetsDir(projectId: String): File = File(projectDir(projectId), ASSETS_DIR_NAME)

    override fun stagingDir(): File = staging

    override fun exportsDir(): File = exports

    override fun thumbnailFile(projectId: String): File =
        File(projectDir(projectId), THUMBNAIL_FILE_NAME)

    override fun resolveAsset(projectId: String, relativePath: String): File {
        val projectRoot = projectDir(projectId).canonicalFile
        val target = File(projectRoot, relativePath).canonicalFile
        require(target.path.startsWith(projectRoot.path + File.separator)) {
            "Asset path escapes project directory: $relativePath"
        }
        return target
    }

    override fun deleteProjectFiles(projectId: String): Boolean =
        projectDir(projectId).deleteRecursively()

    override fun purgeOrphanProjectDirs(activeProjectIds: Set<String>, olderThanMillis: Long): Int {
        val dirs = projectsDir.listFiles()?.filter { it.isDirectory } ?: return 0
        var removed = 0
        for (dir in dirs) {
            if (dir.name in activeProjectIds) continue
            if (dir.lastModified() <= olderThanMillis && dir.deleteRecursively()) {
                removed++
            }
        }
        return removed
    }

    override fun purgeOldExports(olderThanMillis: Long): Int = purgeFiles(exports, olderThanMillis)

    override fun purgeStaging(olderThanMillis: Long): Int = purgeFiles(staging, olderThanMillis)

    private fun purgeFiles(directory: File, olderThanMillis: Long): Int {
        val entries = directory.listFiles() ?: return 0
        var removed = 0
        for (entry in entries) {
            if (entry.lastModified() <= olderThanMillis) {
                val deleted = if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
                if (deleted) removed++
            }
        }
        return removed
    }
}
