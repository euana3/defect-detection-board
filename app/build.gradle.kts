plugins {
    id("com.android.application")
}

android {
    namespace = "com.eboard.defect"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.eboard.defect"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        // RealWear 520 and modern displays are 64-bit ARM
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    // Camera (used on the RealWear only)
    val camerax = "1.6.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Display <-> RealWear link over Wi-Fi
    implementation("org.java-websocket:Java-WebSocket:1.6.0")
}
