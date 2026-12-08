plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tennomarket.scanner"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tennomarket.scanner"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    signingConfigs {
        create("tenno") {
            storeFile = file("tennomarket.p12")
            storeType = "PKCS12"
            storePassword = "tennomarket2026"
            keyAlias = "tennomarket"
            keyPassword = "tennomarket2026"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("tenno")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("tenno")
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

dependencies {
}
