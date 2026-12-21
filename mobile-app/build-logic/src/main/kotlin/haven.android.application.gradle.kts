plugins {
    id("com.android.application")
}

android {
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        // Golden baseline: Android 16 (API 36) only. No backwards-compat shims,
        // no AppCompat — every device runs the latest platform, so
        // edge-to-edge, predictive back and large-screen rules are assumed.
        // (Desugaring is still enabled in :app — foc-cache 0.8.0 requires it.)
        minSdk = 36
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // UseTomlInstead (68 hits): migrating every inline version to the catalog
        // is its own mechanical pass, not a lint fix. The gate that matters is
        // errors (NewApi etc.) — warnings stay visible in the CI report.
        disable.add("UseTomlInstead")
    }
}
