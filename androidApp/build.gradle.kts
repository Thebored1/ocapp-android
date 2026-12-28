import java.util.Properties

/** Your own backend settings, from local.properties or .env (both gitignored). All optional: see docs/SETUP.md. */
fun localSetting(name: String): String {
    val props = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { props.load(it) }
    props.getProperty(name)?.let { return it.trim() }
    rootProject.file(".env").takeIf { it.exists() }?.readLines()?.forEach { line ->
        val (k, v) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: return@forEach
        if (k.trim() == name) return v.trim().removeSurrounding("\"")
    }
    return ""
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    // Renders screens to PNGs on the PC (./gradlew :androidApp:recordPaparazziDebug), no phone needed.
    alias(libs.plugins.paparazzi)
}

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "dev.ocapp.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.ocapp"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.7.0"
        buildConfigField("String", "SUPABASE_URL", "\"${localSetting("SUPABASE_URL")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${localSetting("SUPABASE_ANON_KEY")}\"")
        buildConfigField("String", "RELAY_URL", "\"${localSetting("RELAY_URL")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the same debug key as earlier builds, so it installs over them and keeps your data.
            // A release build isn't debuggable: Compose runs several times faster than in a debug build.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            // Duplicate metadata from PDFBox / Ktor / jsoup jars.
            excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
        }
    }
}

dependencies {
    implementation(libs.okhttp)
    implementation(libs.play.services.code.scanner)   // "Link desktop": scans the desktop app's QR code
    implementation("androidx.fragment:fragment:1.7.1")   // the scanner pulls in Fragment 1.0, too old for the Activity Result API
    implementation(project(":shared"))
    implementation(project(":ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work)   // checks for finished scheduled tasks in the background
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.commonmark)
    implementation(libs.commonmark.gfm.tables)
    implementation(libs.pdfbox.android)   // for PDFBoxResourceLoader.init
    implementation(libs.jlatexmath.android)   // typesets formulas in answers
    debugImplementation(libs.androidx.compose.ui.tooling)
}
