import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// :web —— Web 壳，Kotlin/Wasm 跑在浏览器里，界面来自 :shared。
//   ./gradlew :web:wasmJsBrowserDevelopmentRun   本地开发服务器
//   ./gradlew :web:wasmJsBrowserDistribution     静态站点产物（web/build/dist/wasmJs/productionExecutable）
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "mobwriter-web"
        browser {
            commonWebpackConfig {
                outputFileName = "mobwriter-web.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":shared"))
        }
    }
}
