plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.pappicio.ocremote"
    compileSdk = 34

    defaultConfig {
        applicationId = "it.pappicio.ocremote"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.1.2"
    }

    // fixed key in the repo: every build has the same signature, so updates install over the old app
    signingConfigs {
        create("oc") {
            storeFile = file("ocremote.jks")
            storePassword = "ocremote"
            keyAlias = "ocremote"
            keyPassword = "ocremote"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("oc")
        }
        debug {
            signingConfig = signingConfigs.getByName("oc")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
