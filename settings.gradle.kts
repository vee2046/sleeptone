// ---------------------------------------------------------------------------
// 仓库源
//
// 默认用阿里云镜像（国内拉包快）。CI 和海外环境用官方源：
// 设环境变量 SLEEPTONE_MIRROR=none 即可关掉镜像。
//
// 为什么要这么做：镜像站从境外访问经常超时，
// CI 挂在「插件找不到」上会很莫名其妙，而且镜像本身是第三方依赖。
//
// 注意：pluginManagement 这个块是**提前单独求值**的，
// 所以外面定义的变量在里面看不见，两处都得各算一遍。
// ---------------------------------------------------------------------------

pluginManagement {
    repositories {
        if ((System.getenv("SLEEPTONE_MIRROR") ?: "on").lowercase() != "none") {
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public")
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        if ((System.getenv("SLEEPTONE_MIRROR") ?: "on").lowercase() != "none") {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public")
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "sleeptone"

include(":core")
include(":cli")
include(":android-app")
