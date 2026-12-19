plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.viciuz.tellopilot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.viciuz.tellopilot"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        // Fixed key so every build can be installed over the previous one. The keystore is
        // in the (public) repo, so this suits a personal app, not a store release.
        create("shared") {
            storeFile = file("tellopilot.jks")
            storePassword = "tellopilot"
            keyAlias = "tellopilot"
            keyPassword = "tellopilot"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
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
    testImplementation("junit:junit:4.13.2")
}
