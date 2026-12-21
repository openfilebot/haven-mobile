plugins {
    id("haven.android.compose")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

android {
    namespace = "haven.mobile.core.design"
}

dependencies {
    // Domain types leak into component signatures on purpose (MediaKind badge,
    // cache-status chip), so they are `api` rather than `implementation`.
    api(project(":core-domain"))
    // Artwork slots decode off the composition thread (produceState + Dispatchers.IO).
    implementation(libs.kotlinx.coroutines)
    // QrCode component (deposits, WalletConnect pairing).
    implementation(libs.zxing.core)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.layout)
}
