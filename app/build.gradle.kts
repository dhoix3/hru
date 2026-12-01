import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Пульт общается через сообщество VK. Ключ сообщества и его id берутся из
// local.properties (файл в .gitignore) или из переменных окружения, поэтому
// в репозиторий секреты не попадают.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun secret(name: String, fallback: String = ""): String =
    (localProps.getProperty(name)
        ?: System.getenv(name)
        ?: (project.findProperty(name) as String?)
        ?: fallback).trim()

val vkToken: String = secret("vkToken")
val vkGroupId: String = secret("vkGroupId", "0").ifBlank { "0" }

android {
    namespace = "com.shutka.hryu"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.shutka.hryu"
        minSdk = 24
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
        buildConfigField("String", "VK_TOKEN", "\"$vkToken\"")
        buildConfigField("long", "VK_GROUP_ID", "${vkGroupId.toLongOrNull() ?: 0L}L")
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