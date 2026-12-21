import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.library")
}

android {
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            it.failOnNoDiscoveredTests = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        // UseTomlInstead (68 hits): migrating every inline version to the catalog
        // is its own mechanical pass, not a lint fix. The gate that matters is
        // errors (NewApi etc.) — warnings stay visible in the CI report.
        disable.add("UseTomlInstead")
    }
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter-api:6.1.3")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    // Legacy JUnit 4 tests (core-crypto, core-haven-aol) still compile against
    // junit:junit and run through the vintage engine on the same platform.
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:6.1.3")
    testImplementation("io.mockk:mockk:1.14.11")
    testImplementation("app.cash.turbine:turbine:1.2.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}

tasks.withType<Test> {
    useJUnitPlatform()
    failOnNoDiscoveredTests.set(false)
}