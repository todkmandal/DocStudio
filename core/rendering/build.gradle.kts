plugins {
    alias(libs.plugins.docstudio.android.library)
    alias(libs.plugins.docstudio.android.hilt)
}

android {
    namespace = "com.docstudio.core.rendering"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        minSdk {
            version = release(26)
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.files)
    implementation(projects.core.database)
    implementation(projects.core.image)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
