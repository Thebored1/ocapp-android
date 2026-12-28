// Scheduled tasks on the server: the shared core compiled to WebAssembly without any UI, run by a
// Supabase Edge Function (Deno) every few minutes. Same agent, tools and memory as the apps.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs()
        binaries.library()
    }
    compilerOptions {
        optIn.addAll("kotlin.uuid.ExperimentalUuidApi", "kotlin.time.ExperimentalTime", "kotlin.js.ExperimentalJsExport")
    }
    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":shared"))
        }
    }
}
