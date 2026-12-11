plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.valdash.loginprobe"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.valdash.loginprobe"
        minSdk = 26
        targetSdk = 34
        versionCode = 8
        versionName = "1.3.3"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
