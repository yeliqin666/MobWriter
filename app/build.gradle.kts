plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

fun mobwriterValue(property: String, env: String): String {
    val fromProperty = providers.gradleProperty(property).orNull?.trim().orEmpty()
    if (fromProperty.isNotEmpty()) return fromProperty
    return System.getenv(env)?.trim().orEmpty()
}

fun updateSlug(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    val ok = trimmed.matches(Regex("^[A-Za-z0-9_.-]{1,100}$")) &&
        !trimmed.contains("..") &&
        !trimmed.startsWith(".") &&
        !trimmed.startsWith("-") &&
        !trimmed.endsWith(".") &&
        !trimmed.endsWith("-")
    require(ok) { "Update repository owner and name must be GitHub slugs" }
    return trimmed
}

val updateOwner = updateSlug(mobwriterValue("mobwriter.updateOwner", "MOBWRITER_UPDATE_OWNER"))
val updateRepo = updateSlug(mobwriterValue("mobwriter.updateRepo", "MOBWRITER_UPDATE_REPO"))
val publishedVersionCode = mobwriterValue("mobwriter.versionCode", "MOBWRITER_VERSION_CODE").toIntOrNull()?.takeIf { it > 0 }
val publishedVersionName = mobwriterValue("mobwriter.versionName", "MOBWRITER_VERSION_NAME")
    .takeIf { it.matches(Regex("^[A-Za-z0-9._+-]{1,40}$")) }
// Release signing passwords come from the environment so they stay off the Gradle command line.
// The release workflow requires ANDROID_KEYSTORE_* secrets and does not mint a debug key. See release-apk.yml.
val releaseStoreFile = mobwriterValue("mobwriter.storeFile", "MOBWRITER_STORE_FILE")
val releaseStorePassword = mobwriterValue("mobwriter.storePassword", "MOBWRITER_STORE_PASSWORD")
val releaseKeyAlias = mobwriterValue("mobwriter.keyAlias", "MOBWRITER_KEY_ALIAS")
val releaseKeyPassword = mobwriterValue("mobwriter.keyPassword", "MOBWRITER_KEY_PASSWORD")
val hasReleaseKey = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it.isNotEmpty() }

android {
    namespace = "dev.mobwriter.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.mobwriter.app"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = publishedVersionCode ?: 1
        versionName = publishedVersionName ?: "1.0.0"
        buildConfigField("String", "UPDATE_OWNER", "\"$updateOwner\"")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("mobwriter.testInstall").orNull == "true") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = "-preview"
                manifestPlaceholders["appLabel"] = "墨哺测试版"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseKey) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    androidResources {
        localeFilters += "zh"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // 安装包从 GitHub Release 整包下载。API 35 起 AGP 默认不压缩 dex，方便 ART mmap，
        // 但整包下载会大一截。dex 压进 APK，安装时再解开。
        // 原生库保持不压缩、按 16 KB 页对齐，Android 15 才能直接加载。
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = false }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // Keep x86_64 so the published APK can be launch-tested without repackaging it.
        variant.packaging.jniLibs.excludes.add("lib/x86/**")
    }
}

dependencies {
    implementation(project(":core"))
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.4")
    // 顶栏渐进模糊、底栏毛玻璃的采样（Apache-2.0）
    implementation("io.github.kyant0:backdrop:2.0.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.0.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("ru.noties:jlatexmath-android:0.2.0")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
