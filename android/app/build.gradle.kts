plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tw.dodgewalls"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tw.dodgewalls"
        minSdk = 30
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"

        ndk {
            // sirf phone ABIs (x86/x86_64 libs hata do -> APK ~24 MB chhota)
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            // ek hi fixed key: har naya build purane app ke upar update ho jayega
            storeFile = file("dodgewalls.p12")
            storePassword = "dodgewalls123"
            keyAlias = "dodgewalls"
            keyPassword = "dodgewalls123"
            storeType = "PKCS12"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity:1.9.0")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
    implementation("com.google.android.filament:filament-android:1.75.0")
    implementation("com.google.android.filament:gltfio-android:1.75.0")
}
