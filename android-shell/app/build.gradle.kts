plugins {
    id("com.android.application")
}

android {
    namespace = "edu.swjtu.clubapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.swjtu.clubapp"
        minSdk = 26              // Android 8.0，覆盖绝大多数手机
        targetSdk = 36
        versionCode = 5
        versionName = "1.0.4"
    }

    buildTypes {
        release {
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
}

// 这个套壳不加任何第三方依赖：WebView 是 Android 框架自带的，
// 所以 APK 只有几百 KB，构建也最快。
dependencies {
}
