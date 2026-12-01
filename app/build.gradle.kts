import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Токен Telegram-бота можно положить в local.properties (файл не попадает в git):
//   telegramToken=123456:AA...
// или в переменную окружения TELEGRAM_TOKEN, или в gradle.properties.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val telegramToken: String = (
    localProps.getProperty("telegramToken")
        ?: System.getenv("TELEGRAM_TOKEN")
        ?: (project.findProperty("telegramToken") as String?)
        ?: ""
    ).trim()

android {
    namespace = "com.shutka.hryu"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.shutka.hryu"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
        buildConfigField("String", "TELEGRAM_TOKEN", "\"$telegramToken\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
