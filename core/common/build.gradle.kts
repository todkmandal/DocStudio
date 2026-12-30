plugins {
    alias(libs.plugins.docstudio.android.library)
    alias(libs.plugins.docstudio.android.hilt)
}

android {
    namespace = "com.docstudio.core.common"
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
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
