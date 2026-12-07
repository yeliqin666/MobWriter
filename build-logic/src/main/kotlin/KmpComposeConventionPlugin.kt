import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * `mobwriter.kmp.compose` —— 在 `mobwriter.kmp.library` 之上加 Compose Multiplatform 与 Miuix。
 * 共享 UI 的模块都用它，Android、桌面和 iOS 用同一套组件。
 */
class KmpComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        configureKmpLibrary()
        with(pluginManager) {
            apply("org.jetbrains.compose")
            apply("org.jetbrains.kotlin.plugin.compose")
        }
        val catalog = libs
        val kotlin = extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.sourceSets.getByName("commonMain").dependencies {
            api(catalog.lib("jb-compose-runtime"))
            api(catalog.lib("jb-compose-foundation"))
            api(catalog.lib("jb-compose-ui"))
            api(catalog.lib("miuix-ui-kmp"))
        }
    }
}
