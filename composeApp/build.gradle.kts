plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    jvmToolchain(21)

    android {
        namespace = "cz.mares.dualcam.shared"
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = 24
    }

    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
        }
    }

    sourceSets {
        androidMain.dependencies {
            api("androidx.activity:activity-compose:1.13.0")
            api("androidx.compose.ui:ui-tooling-preview:1.13.0")
            implementation("androidx.camera:camera-core:1.7.0")
            implementation("androidx.camera:camera-camera2:1.7.0")
            implementation("androidx.camera:camera-lifecycle:1.7.0")
            implementation("androidx.camera:camera-view:1.7.0")
        }
        commonMain.dependencies {
            api(compose.runtime)
            api(compose.foundation)
            api(compose.material3)
            api(compose.ui)
        }
    }
}
