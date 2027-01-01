plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing: the keystore path and password come from the environment, never from this repository.
//   HOME_KEYSTORE      path to the PKCS12 keystore
//   HOME_KEY_PASSWORD  its password (store and key)
//   HOME_KEY_ALIAS     key alias, "livetv" if unset
val keystorePath: String? = System.getenv("HOME_KEYSTORE")

android {
    namespace = "io.github.swift101.home"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.swift101.home"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("HOME_VERSION_CODE") ?: "1").toInt()
        versionName = "1.0"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storeType = "pkcs12"
                storePassword = System.getenv("HOME_KEY_PASSWORD")
                keyAlias = System.getenv("HOME_KEY_ALIAS") ?: "livetv"
                keyPassword = System.getenv("HOME_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Not shrunk or obfuscated: the app is tiny, and the APK should match the source one to one.
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // A small ADB client (Apache 2.0). Used only by SelfSetup, to talk to the stick's own ADB at 127.0.0.1.
    implementation("dev.mobile:dadb:2.0.0")
}
