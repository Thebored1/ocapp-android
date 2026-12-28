plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.library)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)

    androidTarget()
    jvm()
    // The website (Cloudflare Pages): the same core, running in the browser.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs { browser() }

    compilerOptions {
        optIn.addAll("kotlin.uuid.ExperimentalUuidApi", "kotlin.time.ExperimentalTime", "kotlin.concurrent.atomics.ExperimentalAtomicApi")
    }

    sourceSets {
        commonMain.dependencies {
            // api: these types appear in the shared module's public API (Flow, JsonElement, HttpClient).
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            // Account + sync (phone and website).
            api(project.dependencies.platform(libs.supabase.bom))
            api(libs.supabase.auth)
            api(libs.supabase.postgrest)
        }
        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
            implementation(libs.kotlinx.browser)
        }

        // Code shared by the JVM (CLI) and Android: HTML extraction with jsoup + Readability4J.
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libs.jsoup)
                implementation(libs.readability4j)
                api(libs.sqldelight.coroutines)
            }
        }
        androidMain {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(libs.ktor.client.okhttp)
                implementation(libs.pdfbox.android)
                api(libs.sqldelight.android.driver)
            }
        }
        jvmMain {
            dependsOn(jvmCommonMain)
            dependencies {
                // Also listed here: jvmCommonMain's own dependencies don't reach the CLI's runtime classpath.
                implementation(libs.jsoup)
                implementation(libs.readability4j)
                implementation(libs.ktor.client.okhttp)
                implementation(libs.pdfbox)
            }
        }

        jvmTest.dependencies {
            implementation(libs.sqldelight.sqlite.driver)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
    }
}

sqldelight {
    databases {
        create("OcappDatabase") {
            packageName.set("dev.ocapp.core.db")
            // Generated code is used from jvmCommonMain (JVM + Android), not commonMain.
            srcDirs.setFrom("src/jvmCommonMain/sqldelight")
        }
    }
}

android {
    namespace = "dev.ocapp.core"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
    }
}
