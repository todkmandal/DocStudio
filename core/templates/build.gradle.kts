plugins {
    alias(libs.plugins.docstudio.jvm.library)
}

dependencies {
    api(projects.core.model)
    testImplementation(libs.junit)
}
