pluginManagement {
    repositories {
        // 国内网络下阿里云镜像明显更快；失败时自动回落到官方源
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/public")
        mavenCentral()
    }
}

rootProject.name = "campus-club-app"
