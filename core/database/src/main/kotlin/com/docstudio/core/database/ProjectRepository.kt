package com.docstudio.core.database

import androidx.room.withTransaction
import com.docstudio.core.common.coroutines.IoDispatcher
import com.docstudio.core.common.time.TimeProvider
import com.docstudio.core.model.DocStudioJson
import com.docstudio.core.model.Project
import com.docstudio.core.model.ProjectDetails
import com.docstudio.core.model.ProjectSummary
import com.docstudio.core.model.Retention
import com.docstudio.core.model.newDocumentId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local project storage. All reads filter out projects whose 24 hour TTL has
 * elapsed, even before the background cleaner has physically removed them.
 */
interface ProjectRepository {
    fun observeProjects(): Flow<List<ProjectSummary>>
    fun observeProject(id: String): Flow<ProjectDetails?>
    suspend fun getProject(id: String): ProjectDetails?
    suspend fun createProject(name: String): ProjectDetails
    suspend fun saveProject(project: Project): ProjectDetails
    suspend fun renameProject(id: String, name: String): ProjectDetails?
    suspend fun deleteProject(id: String)

    /** Deletes expired rows and returns their ids so files can be removed too. */
    suspend fun deleteExpired(nowMillis: Long): List<String>

    /** Ids that still exist in the database, used to find orphan project folders. */
    suspend fun existingProjectIds(): Set<String>
}

@Singleton
class RoomProjectRepository @Inject constructor(
    private val database: DocStudioDatabase,
    private val projectDao: ProjectDao,
    private val timeProvider: TimeProvider,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ProjectRepository {

    override fun observeProjects(): Flow<List<ProjectSummary>> =
        projectDao.observeSummaries().map { rows ->
            val now = timeProvider.nowMillis()
            rows.map { it.toSummary() }.filterNot { it.isExpired(now) }
        }

    override fun observeProject(id: String): Flow<ProjectDetails?> =
        projectDao.observeById(id).map { entity ->
            entity
                ?.takeUnless { it.expiresAtMillis <= timeProvider.nowMillis() }
                ?.toDetails()
        }

    override suspend fun getProject(id: String): ProjectDetails? = withContext(ioDispatcher) {
        projectDao.getById(id)
            ?.takeUnless { it.expiresAtMillis <= timeProvider.nowMillis() }
            ?.toDetails()
    }

    override suspend fun createProject(name: String): ProjectDetails = withContext(ioDispatcher) {
        val now = timeProvider.nowMillis()
        val project = Project(
            id = newDocumentId(),
            name = name.trim().ifBlank { DEFAULT_PROJECT_NAME },
        )
        val entity = project.toEntity(
            createdAtMillis = now,
            updatedAtMillis = now,
            expiresAtMillis = Retention.expiresAt(now),
            thumbnailPath = null,
        )
        projectDao.upsert(entity)
        ProjectDetails(project = project, summary = entity.toSummary())
    }

    override suspend fun saveProject(project: Project): ProjectDetails = withContext(ioDispatcher) {
        val now = timeProvider.nowMillis()
        val existing = projectDao.getById(project.id)
        val entity = project.toEntity(
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now,
            expiresAtMillis = Retention.expiresAt(now),
            thumbnailPath = existing?.thumbnailPath,
        )
        projectDao.upsert(entity)
        ProjectDetails(project = project, summary = entity.toSummary())
    }

    override suspend fun renameProject(id: String, name: String): ProjectDetails? =
        withContext(ioDispatcher) {
            val existing = projectDao.getById(id) ?: return@withContext null
            val now = timeProvider.nowMillis()
            val project = existing.toProject()
                .copy(name = name.trim().ifBlank { DEFAULT_PROJECT_NAME })
            val entity = existing.copy(
                name = project.name,
                updatedAtMillis = now,
                expiresAtMillis = Retention.expiresAt(now),
                pageCount = project.pages.size,
            )
            projectDao.upsert(entity)
            ProjectDetails(project = project, summary = entity.toSummary())
        }

    override suspend fun deleteProject(id: String) = withContext(ioDispatcher) {
        projectDao.deleteById(id)
    }

    override suspend fun deleteExpired(nowMillis: Long): List<String> =
        withContext(ioDispatcher) {
            database.withTransaction {
                val ids = projectDao.expiredIds(nowMillis)
                if (ids.isNotEmpty()) projectDao.deleteExpiredRows(nowMillis)
                ids
            }
        }

    override suspend fun existingProjectIds(): Set<String> = withContext(ioDispatcher) {
        projectDao.allIds().toSet()
    }

    private companion object {
        const val DEFAULT_PROJECT_NAME = "Untitled document"
    }
}

private fun Project.toEntity(
    createdAtMillis: Long,
    updatedAtMillis: Long,
    expiresAtMillis: Long,
    thumbnailPath: String?,
): ProjectEntity = ProjectEntity(
    id = id,
    name = name,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    expiresAtMillis = expiresAtMillis,
    pageCount = pages.size,
    thumbnailPath = thumbnailPath,
    documentJson = DocStudioJson.encodeToString(Project.serializer(), this),
)

private fun ProjectEntity.toProject(): Project =
    DocStudioJson.decodeFromString(Project.serializer(), documentJson)

private fun ProjectEntity.toSummary(): ProjectSummary = ProjectSummary(
    id = id,
    name = name,
    pageCount = pageCount,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    expiresAtMillis = expiresAtMillis,
    thumbnailPath = thumbnailPath,
)

private fun ProjectEntity.toDetails(): ProjectDetails = ProjectDetails(
    project = toProject(),
    summary = toSummary(),
)

private fun ProjectSummaryRow.toSummary(): ProjectSummary = ProjectSummary(
    id = id,
    name = name,
    pageCount = pageCount,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
    expiresAtMillis = expiresAtMillis,
    thumbnailPath = thumbnailPath,
)
