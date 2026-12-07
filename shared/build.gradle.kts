// :shared —— KMP 共享层（android / jvm / iOS / Web）。现在只有一个跨端的应用壳，
// 之后把 :core 的业务逻辑和 :app 的界面逐步迁进来。
// Web 壳（:web）直接依赖本模块的 wasmJs 产物。
plugins {
    id("mobwriter.kmp.compose")
}

kotlin {
    // iOS 壳（iosApp/）链接的 framework。
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }
}
