pluginManagement {
    // 约定插件：mobwriter.kmp.library / mobwriter.kmp.compose
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 不用 FAIL_ON_PROJECT_REPOS：Kotlin/Wasm 会以工程级仓库加 Node、Yarn 和 Binaryen 的下载源，而且关不掉。
    // PREFER_SETTINGS 下工程级仓库被忽略，所以这几个下载源在下面显式声明，并用 includeModule 锁死到对应构件。
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        ivy("https://nodejs.org/dist") {
            name = "Node Distributions at https://nodejs.org/dist"
            patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
            metadataSources { artifact() }
            content { includeModule("org.nodejs", "node") }
        }
        ivy("https://github.com/yarnpkg/yarn/releases/download") {
            name = "Yarn Distributions at https://github.com/yarnpkg/yarn/releases/download"
            patternLayout { artifact("v[revision]/[artifact](-v[revision]).[ext]") }
            metadataSources { artifact() }
            content { includeModule("com.yarnpkg", "yarn") }
        }
        ivy("https://github.com/WebAssembly/binaryen/releases/download") {
            name = "Binaryen Distributions at https://github.com/WebAssembly/binaryen/releases/download"
            patternLayout { artifact("version_[revision]/binaryen-version_[revision]-[classifier].[ext]") }
            metadataSources { artifact() }
            content { includeModule("com.github.webassembly", "binaryen") }
        }
    }
}

rootProject.name = "MobWriter"
include(":core", ":app")

// ── KMP ──
// :shared  共享层（android / jvm / iOS / Web）。界面和业务逻辑会逐步从 :app、:core 迁到这里。
// :desktop 桌面壳（Windows / Linux / macOS），Compose Desktop 窗口。
// :web     Web 壳，Kotlin/Wasm 跑在浏览器里。
// iOS 壳在 iosApp/（XcodeGen 工程），链接 :shared 产出的 Shared.framework。
include(":shared")
include(":desktop")
include(":web")
