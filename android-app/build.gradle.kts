import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// ---------------------------------------------------------------------------
// 版本号：唯一真源在 gradle.properties
// ---------------------------------------------------------------------------
// appVersionName  语义化版本，用户看得见，GitHub Release 的 tag 也用它
// appVersionCode  单调递增整数，Android 用它判断「是不是更新的版本」
// githubRepo      App 检查更新时去哪个仓库查
fun prop(name: String): String? =
    (project.findProperty(name) as String?)?.trim()?.takeIf { it.isNotEmpty() }

val appVersionName: String = prop("appVersionName") ?: "0.0.0"
val appVersionCode: Int = prop("appVersionCode")?.toIntOrNull() ?: 1
val githubRepo: String = prop("githubRepo") ?: "OWNER/REPO"

// ---------------------------------------------------------------------------
// 签名配置
// ---------------------------------------------------------------------------
// 本地编译的 APK 和 GitHub Release 上的 APK 必须用同一把钥匙，
// 否则用户装完本地版再从 Release 升级会报「签名不一致，装不上」。
// 所以 debug 和 release 两个 buildType 共用一个 signingConfig。
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "org.sleeptone.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.sleeptone.android"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        buildConfigField("String", "VERSION_NAME", "\"$appVersionName\"")
        buildConfigField("int", "VERSION_CODE", "$appVersionCode")
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("shared") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.findByName("shared")
        }
        release {
            // 和 debug 用同一把钥匙，见上面的说明
            signingConfig = signingConfigs.findByName("shared")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

/**
 * 把打好的 APK 复制到项目根目录，方便直接安装。
 *
 * 每次执行 `:android-app:assembleDebug` 都会自动跑一次，
 * 所以根目录里的 `sleeptone-debug.apk` 永远是最新构建产物。
 *
 * 这里用普通任务 + doLast 手动复制，而不是 Copy 任务：
 * Copy 任务把项目根目录声明成输出目录后，Gradle 会认为
 * `createDebugApkListingFileRedirect` 读了本任务的输出却没声明依赖 → 构建失败。
 */
val copyApkToRoot = tasks.register("copyApkToRoot") {
    group = "build"
    description = "把 debug APK 复制到项目根目录"
    val apk = layout.buildDirectory.file("outputs/apk/debug/android-app-debug.apk")
    val target = rootProject.file("sleeptone-debug.apk")
    doLast {
        val src = apk.get().asFile
        if (!src.exists()) {
            logger.lifecycle("APK 不存在，跳过复制：${src.absolutePath}")
            return@doLast
        }
        src.copyTo(target, overwrite = true)
        logger.lifecycle("APK 已复制到项目根目录：${target.name}")
    }
}

/** release 版也复制一份，方便本地直接测「升级安装」流程 */
val copyReleaseApkToRoot = tasks.register("copyReleaseApkToRoot") {
    group = "build"
    description = "把 release APK 复制到项目根目录"
    val apk = layout.buildDirectory.file("outputs/apk/release/android-app-release.apk")
    val target = rootProject.file("sleeptone-release.apk")
    doLast {
        val src = apk.get().asFile
        if (!src.exists()) {
            logger.lifecycle("APK 不存在，跳过复制：${src.absolutePath}")
            return@doLast
        }
        src.copyTo(target, overwrite = true)
        logger.lifecycle("release APK 已复制到项目根目录：${target.name}")
    }
}

// AGP 在配置阶段之后才注册 assembleDebug，所以要用 matching + configureEach
// 延迟绑定，否则配置期就会报 "Task with name 'assembleDebug' not found"。
tasks.matching { it.name == "assembleDebug" }.configureEach {
    finalizedBy(copyApkToRoot)
}
tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(copyReleaseApkToRoot)
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    useJUnit()
    // 真实 APK 的签名块测试（可选）：
    // ./gradlew :android-app:testDebugUnitTest -Dsleeptone.test.apk=/path/to/xxx.apk
    System.getProperty("sleeptone.test.apk")?.let {
        systemProperty("sleeptone.test.apk", it)
    }
}
