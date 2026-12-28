plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.paparazzi) apply false
}

// The WebAssembly (task runner) build uses the Node.js already installed (no download into a project repository),
// and npm rather than Yarn.
allprojects {
    // Every Node.js setup (root and per-project, JS and Wasm) uses the installed `node`.
    plugins.withType<org.jetbrains.kotlin.gradle.targets.web.nodejs.CommonNodeJsPlugin> {
        extensions.findByType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>()?.apply { download.set(false); command.set("node") }
        extensions.findByType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>()?.apply { download.set(false); command.set("node") }
    }
    plugins.withType<org.jetbrains.kotlin.gradle.targets.web.nodejs.CommonNodeJsRootPlugin> {
        extensions.findByType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>()?.apply { download.set(false); command.set("node") }
        extensions.findByType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>()?.apply { download.set(false); command.set("node") }
    }
    // Binaryen comes from the repository declared in settings.gradle.kts.
    plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin> {
        extensions.configure<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec> { downloadBaseUrl.set(null as String?) }
    }
}
