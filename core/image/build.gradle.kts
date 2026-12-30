plugins {
    alias(libs.plugins.docstudio.android.library)
}

android {
    namespace = "com.docstudio.core.image"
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
    implementation(libs.zxing.core)
    implementation(libs.kotlinx.coroutines.android)
}
