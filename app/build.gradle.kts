plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.maalsi.blackout.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.maalsi.blackout"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.5.0-p4b"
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

    buildFeatures {
        compose = true
        // P4a: MeshService + DeviceIdentity screen read VERSION_NAME for the
        // PRESENCE version bytes and the "v0.4.0-p4a" label.
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))

    // NOTE (P1 deviation, see report): androidx has moved several 2026 libraries to
    // require AGP >= 9.1.0 + compileSdk 37 (compose ui 1.12.x+, lifecycle 2.11.x,
    // navigation 2.10.x). With the pinned AGP 8.13.0 + compileSdk 36, the closest
    // compatible set (verified via each AAR's aar-metadata minAndroidGradlePluginVersion)
    // is: BOM 2026.06.01 (compose 1.11.4, material3 1.4.0), navigation 2.9.6,
    // lifecycle-runtime-compose 2.10.0 — all minAgp 8.6.0 / minCompileSdk 35.
    val composeBom = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // Vector icons beyond the core set (Bolt, Backpack, Psychology, MenuBook…).
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    // P1 progression persistence (kit checklist + quiz result).
    implementation("androidx.datastore:datastore-preferences:1.3.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}