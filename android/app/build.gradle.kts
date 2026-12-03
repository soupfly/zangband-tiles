plugins {
    id("com.android.application")
}

android {
    namespace = "com.zangtiles"
    compileSdk = 34
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.zangtiles"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.3.0"
        ndk {
            abiFilters += listOf("arm64-v8a") // modern phones; keeps builds quick
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    androidResources {
        noCompress += "wav" // SoundPool reads the sounds straight from the APK
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
