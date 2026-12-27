plugins {
    id("com.android.application")
}

android {
    namespace = "com.auralis.fxdspfeasibility"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.auralis.fxdspfeasibility"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-feasibility"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DFXDSP_BUILD_HOST_TESTS=OFF",
                    "-DFXDSP_ENABLE_AUTO_FETCH=ON",
                    "-DANDROID_STL=c++_shared"
                )
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}
