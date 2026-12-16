plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    androidTarget {
        compilations.all {
            // Known KMP pitfall: androidTarget() defaults to jvmTarget 1.8, which is
            // inconsistent with the Java 17 compileOptions below. Align everything to 17.
            compileTaskProvider.configure {
                compilerOptions {
                    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
                }
            }
        }
    }

    // Open door for a future iOS target (out of P1 scope):
    // iosArm64()
    // iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            // P2P dependency, declared now so P2 starts clean. Not used in P1.
            implementation("com.juul.kable:kable-core:0.46.1")
        }
        androidMain.dependencies {
            // P2 only: runtime BLE permission handling for Kable.
            implementation("com.juul.kable:kable-default-permissions:0.46.1")
        }
    }
}

android {
    namespace = "com.maalsi.blackout.shared"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}