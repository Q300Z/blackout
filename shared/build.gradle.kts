plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.cash.sqldelight")
}

// P2: P2P alert inbox + dedup table (see docs/DEMO-P2.md).
// P4b (v2): private-messages table. SQLDelight 2.x has no `version` DSL —
// the schema version is derived from the migration files: `migrations/1.sqm`
// upgrades v1 → v2, so existing blackout.db files auto-migrate on open.
sqldelight {
    databases {
        create("BlackoutDb") {
            packageName.set("com.maalsi.blackout.data.db")
            verifyMigrations.set(true)
        }
    }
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
            // P2: SQLDelight runtime (generated BlackoutDb API lives in commonMain).
            implementation("app.cash.sqldelight:runtime:2.4.1")
        }
        androidMain.dependencies {
            // NB: kable-default-permissions was REMOVED — it is a manifest-only
            // artifact whose ACCESS_FINE_LOCATION carries maxSdkVersion=30, and
            // the manifest merger kept that cap over our own uncapped declaration.
            // Result: fine location was never grantable on API 31+ → the tracer
            // (GPS) was dead on modern devices. Permissions are now declared by
            // the app manifest itself (see app/src/main/AndroidManifest.xml).
            // P2: Android SQLite driver for BlackoutDb + Ed25519 (BouncyCastle).
            implementation("app.cash.sqldelight:android-driver:2.4.1")
            implementation("org.bouncycastle:bcprov-jdk18on:1.87")
        }
        androidUnitTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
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