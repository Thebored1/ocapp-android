// The phone app's UI: theme, components, message rendering, the chat screen.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
    androidTarget()

    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlin.io.encoding.ExperimentalEncodingApi")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":shared"))
            api(compose.runtime)
            api(compose.foundation)
            api(compose.material3)
            api(compose.ui)
            api(compose.components.resources)
            api(libs.cmp.icons.extended)
            api(libs.markdown.renderer.m3)
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "dev.ocapp.ui.res"
}

android {
    namespace = "dev.ocapp.ui"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
}
