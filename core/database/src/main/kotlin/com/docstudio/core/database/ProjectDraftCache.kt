package com.docstudio.core.database

import com.docstudio.core.model.Project
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory cache of the newest edited [Project] state, updated on every edit
 * (before the debounced Room save completes). Export and print screens read
 * this first so they always see the latest edits even when the user navigates
 * immediately after changing something.
 */
@Singleton
class ProjectDraftCache @Inject constructor() {

    private val drafts = ConcurrentHashMap<String, Project>()

    fun put(project: Project) {
        drafts[project.id] = project
    }

    fun get(projectId: String): Project? = drafts[projectId]

    fun remove(projectId: String) {
        drafts.remove(projectId)
    }
}
