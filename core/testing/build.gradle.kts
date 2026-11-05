// Shared test fixtures (FakeClock, builders, Robolectric helpers) are added in M01-P01-T05.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.daftar.testing"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core:domain"))
    api(libs.junit4)
    api(libs.kotlinx.coroutines.test)
    api(libs.turbine)

    testImplementation(libs.junit4)
}
