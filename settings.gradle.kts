pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "DocStudio"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")
include(":core:model")
include(":core:templates")
include(":core:agent")
include(":core:common")
include(":core:geometry")
include(":core:database")
include(":core:datastore")
include(":core:files")
include(":core:image")
include(":core:rendering")
include(":core:print")
include(":core:ads")
include(":core:designsystem")
include(":feature:home")
include(":feature:shop")
include(":feature:settings")
include(":feature:editor")
include(":feature:export")
include(":feature:printpreview")
