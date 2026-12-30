package com.docstudio.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {

    @Query(
        "SELECT id, name, pageCount, createdAtMillis, updatedAtMillis, expiresAtMillis, thumbnailPath " +
            "FROM projects ORDER BY updatedAtMillis DESC",
    )
    fun observeSummaries(): Flow<List<ProjectSummaryRow>>

    @Query("SELECT * FROM projects WHERE id = :id")
    fun observeById(id: String): Flow<ProjectEntity?>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun getById(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT id FROM projects WHERE expiresAtMillis <= :nowMillis")
    suspend fun expiredIds(nowMillis: Long): List<String>

    @Query("DELETE FROM projects WHERE expiresAtMillis <= :nowMillis")
    suspend fun deleteExpiredRows(nowMillis: Long): Int

    @Query("SELECT id FROM projects")
    suspend fun allIds(): List<String>
}
