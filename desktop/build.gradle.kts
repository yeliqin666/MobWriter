import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// :desktop —— 桌面壳（Windows / Linux / macOS），Compose Desktop 原生窗口，界面来自 :shared。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    // viewModelScope 等要用桌面的 Dispatchers.Main。
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "dev.mobwriter.desktop.MainKt"
        nativeDistributions {
            // jpackage 不能交叉打包：Msi 在 Windows、Deb 在 Linux、Dmg 在 macOS 上各自产出。
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Dmg)
            packageName = "MobWriter"
            packageVersion = "1.0.0"
            description = "墨哺：编辑 Hexo 和 Astro 博客"
        }
    }
}
