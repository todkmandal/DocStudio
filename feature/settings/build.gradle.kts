plugins {
    alias(libs.plugins.docstudio.android.library.compose)
    alias(libs.plugins.docstudio.android.hilt)
}

android {
    namespace = "com.docstudio.feature.settings"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        minSdk {
            version = release(26)
        }
        // Default: version.json published on the main branch by the release workflow.
        // Override with -Pdocstudio.updateManifestUrl=https://... (or leave blank to use only the paired relay).
        val updateManifestUrl = providers.gradleProperty("docstudio.updateManifestUrl")
            .orElse("https://raw.githubusercontent.com/todkmandal/DocStudio/main/relay/public/app/version.json")
            .get()
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$updateManifestUrl\"")
    }
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(projects.core.agent)
    implementation(projects.core.datastore)
    implementation(projects.core.designsystem)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.zxing.core)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
