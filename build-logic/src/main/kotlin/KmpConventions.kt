import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.ExtensionAware
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

internal val Project.libs: VersionCatalog
    get() = extensions.getByType(VersionCatalogsExtension::class.java).named("libs")

internal fun VersionCatalog.lib(alias: String) = findLibrary(alias).get()

/** `:shared:ui` → `shared-ui`：kotlin_module 与产物名全局唯一，避免同名模块在 APK 里相撞。 */
internal val Project.flatName: String
    get() = path.removePrefix(":").replace(':', '-')

/**
 * android（AGP 9 的 KMP 库插件）+ jvm（桌面）+ iOS（真机 arm64 与 Apple Silicon 模拟器）+ wasmJs（浏览器）。
 * JVM 21、compileSdk 37、minSdk 35，与 :app 一致；namespace = dev.mobwriter.<模块路径>。
 *
 * iOS 目标在 Windows / Linux 上只编 klib（检查代码能否编译），链接 framework 和出包要在 macOS 上做。
 */
internal fun Project.configureKmpLibrary() {
    with(pluginManager) {
        apply("org.jetbrains.kotlin.multiplatform")
        apply("com.android.kotlin.multiplatform.library")
    }

    val kmp = extensions.getByType(KotlinMultiplatformExtension::class.java)
    kmp.jvmToolchain(21)

    val kotlinExtensions = (kmp as ExtensionAware).extensions
    val android = (kotlinExtensions.findByName("android") ?: kotlinExtensions.getByName("androidLibrary"))
        as KotlinMultiplatformAndroidLibraryTarget
    android.namespace = "dev.mobwriter." + path.removePrefix(":").replace(':', '.')
    android.compileSdk = 37
    android.minSdk = 35

    kmp.jvm()
    kmp.iosArm64()
    kmp.iosSimulatorArm64()
    kmp.wasmBrowser()

    val catalog = libs
    kmp.sourceSets.getByName("commonMain").dependencies {
        implementation(catalog.lib("kotlinx-coroutines-core"))
    }
    kmp.sourceSets.getByName("commonTest").dependencies {
        implementation("org.jetbrains.kotlin:kotlin-test")
    }

    val moduleName = "mobwriter-$flatName"
    tasks.withType(KotlinJvmCompile::class.java).configureEach {
        if (!name.contains("Test")) compilerOptions.moduleName.set(moduleName)
    }
}

/**
 * 浏览器目标。不跑 wasm 测试：依赖 Compose 之后要真浏览器（Karma + Chrome）才能跑，
 * 共享逻辑的测试在 jvmTest 里覆盖。
 */
@OptIn(ExperimentalWasmDsl::class)
private fun KotlinMultiplatformExtension.wasmBrowser() {
    wasmJs {
        browser {
            testTask { enabled = false }
        }
    }
}
