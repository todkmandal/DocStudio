package com.docstudio.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Applies KSP and the Hilt Gradle plugin to modules that use dependency injection.
 */
class AndroidHiltConventionPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")
        }
    }
}
