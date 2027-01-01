import java.util.Properties

plugins {
    id("haven.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

// `-Pabi=x86_64` (or a comma-separated list, e.g. `-Pabi=arm64-v8a,x86_64`) builds one APK
// per ABI, named app-<abi>-debug.apk. Without it the APK stays universal, which is what the
// `app-debug` artifact and the x86_64 emulator job already use.
val requestedAbis = providers.gradleProperty("abi").orNull
    ?.split(',')
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    ?.toSet()
    ?.takeIf { it.isNotEmpty() }

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "haven.mobile.app"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "haven.mobile"
        minSdk = 36
        // targetSdk comes from the haven.android.application convention (37).
        // CI passes `-PversionCode=<run_number>` and a tag-derived `-PversionName`
        // (see .github/workflows/android.yml) so release APKs carry their release
        // identity instead of a hard-coded 1 / 0.1.0; local builds keep the defaults.
        versionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
        versionName = providers.gradleProperty("versionName").orNull ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "WALLET_PROJECT_ID", "\"${localProps.getProperty("wallet.projectId", "")}\"")
        buildConfigField("String", "HAVEN_AOL_CANISTER_ID", "\"${localProps.getProperty("haven.aol.canisterId", "")}\"")
        buildConfigField("String", "HAVEN_AOL_IC_HOST", "\"${localProps.getProperty("haven.aol.icHost", "https://ic0.app")}\"")
    }

    // Real release signing activates only when CI provides a keystore via env
    // (HAVEN_KEYSTORE_PATH + passwords/alias — see RELEASING.md "Signing").
    // Absent that, the debug fallback below keeps every build installable.
    // Owner action is adding CI secrets; no code change needed then.
    val releaseKeystorePath = System.getenv("HAVEN_KEYSTORE_PATH")
    val useRealKeystore = !releaseKeystorePath.isNullOrBlank() && file(releaseKeystorePath).exists()

    buildTypes {
        release {
            // R8-minified + resource-shrunk. startup-smoke boots the minified
            // x86_64 twin, so entry-point shrink breaks fail CI. This variant is
            // the primary GitHub-release asset (debug APK attached as fallback).
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (useRealKeystore) {
                signingConfigs.create("releaseKeystore").apply {
                    storeFile = file(releaseKeystorePath)
                    storePassword = System.getenv("HAVEN_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("HAVEN_KEY_ALIAS")
                    keyPassword = System.getenv("HAVEN_KEY_PASSWORD")
                }
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Only when `-Pabi` is given: split the APK by ABI instead of shipping every
    // ABI in one file. Disabled by default so the release artifact is unchanged.
    splits {
        abi {
            isEnable = requestedAbis != null
            isUniversalApk = false
            reset()
            requestedAbis?.let { include(*it.toTypedArray()) }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }

    // Required by io.github.haven-hvn:foc-cache:0.17.0 (declares core library
    // desugaring in its AAR metadata). Source/target compat comes from the
    // haven.android.application convention plugin; only the flag is set here.
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }

}

dependencies {
    // Matches foc-cache's desugar_jdk_libs version for a single desugared core set.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // The app hosts the Hilt component, so it aggregates every @Module on the classpath and its
    // generated code references the bound types by name. Those types therefore have to be on this
    // module's compile classpath — including the ones the app never touches itself (the cache
    // facade, the mirror, the collections repository). Omitting them fails at codegen with an
    // "cannot access class" that points at generated sources rather than at the cause.
    implementation(project(":core-domain"))
    implementation(project(":core-design"))
    implementation(project(":core-wallet"))
    implementation(project(":core-haven-aol"))
    implementation(project(":core-arkiv"))
    implementation(project(":core-collections"))
    implementation(project(":core-crypto"))
    implementation(project(":core-attestation"))
    implementation(project(":core-cache"))
    implementation(project(":core-cache-mirror"))
    implementation(project(":core-security"))
    implementation(project(":core-xmtp"))
    implementation(project(":feature-onboarding"))
    implementation(project(":feature-library"))
    implementation(project(":feature-watch"))
    implementation(project(":feature-community"))
    implementation(project(":feature-launches"))
    implementation(project(":feature-settings"))
    implementation(project(":feature-identity"))
    implementation(platform("com.reown:android-bom:1.6.18"))
    implementation("com.reown:android-core")
    implementation("com.reown:appkit")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    // Icons.Default.{VideoLibrary, Groups, BugReport} in Routes.kt live in the extended set. The
    // compose convention plugin adds this for feature modules; :app uses the application convention,
    // so it needs the dependency explicitly.
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.navigation)
    implementation(libs.hilt.navigation)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.work.runtime)
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-compiler:2.61")
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
