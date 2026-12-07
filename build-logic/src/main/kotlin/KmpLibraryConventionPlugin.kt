import org.gradle.api.Plugin
import org.gradle.api.Project

/** `mobwriter.kmp.library` —— android + jvm + iOS + Web 的纯 Kotlin KMP 库。 */
class KmpLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = target.configureKmpLibrary()
}
