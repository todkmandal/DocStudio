import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "com.docstudio.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.compose.compiler.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("jvmLibrary") {
            id = "docstudio.jvm.library"
            implementationClass = "com.docstudio.buildlogic.JvmLibraryConventionPlugin"
        }
        register("androidApplication") {
            id = "docstudio.android.application"
            implementationClass = "com.docstudio.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "docstudio.android.library"
            implementationClass = "com.docstudio.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidLibraryCompose") {
            id = "docstudio.android.library.compose"
            implementationClass = "com.docstudio.buildlogic.AndroidLibraryComposeConventionPlugin"
        }
        register("androidHilt") {
            id = "docstudio.android.hilt"
            implementationClass = "com.docstudio.buildlogic.AndroidHiltConventionPlugin"
        }
    }
}
