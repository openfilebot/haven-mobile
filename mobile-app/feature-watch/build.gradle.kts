plugins {
    id("haven.android.compose")
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "haven.mobile.feature.watch"
}

dependencies {
    ksp("com.google.dagger:hilt-compiler:2.61")
    implementation(project(":core-domain"))
    implementation(project(":core-attestation"))
    implementation(project(":core-design"))
    implementation(project(":core-haven-aol"))
    implementation(project(":core-crypto"))
    implementation(project(":core-cache"))
    implementation(project(":core-cache-mirror"))
    implementation(project(":core-collections"))
    implementation(project(":core-wallet"))
    // Standalone Trade tab lists launch gate tokens alongside library gates.
    implementation(project(":core-arkiv"))
    // Agent-tab handoff constants (shoutbox route + prefill key) for "ask about this file".
    implementation(project(":feature-community"))
    // FeeDataSource range-decrypts seekable FEE (Scheme 2) streams for video.
    implementation("io.github.haven-hvn:ic-crypto-fee:0.3.0")
    // Pipeline transitions go to the log and the diagnostics trail.
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation(libs.okhttp)
    // QR codes for the deposit guide (EIP-681 payment URIs).
    implementation(libs.zxing.core)
    // Uniswap v4 trading (launch-kotlin-sdk, published to mavenLocal).
    implementation(libs.uniswap.sdk)
    implementation(libs.uniswap.sdk.flow)
    implementation(libs.kotlinx.coroutines)
    implementation(libs.androidx.compose.navigation)
    implementation(libs.hilt.navigation)
    // WindowCompat/insets controller for immersive (system-bar-hiding) feed pages.
    implementation(libs.androidx.core.ktx)
    // ComponentActivity, for picture-in-picture and the SAF launcher.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.media3)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    // FFmpeg software decoders (Vorbis/Opus/FLAC...) for devices without a platform
    // decoder. Wired via NextRenderersFactory in HavenPlaybackService with extension
    // renderers ON, so platform MediaCodec decoders still win when available.
    implementation(libs.nextlib.media3ext)
    // No image loader: viewers decode from the staged plaintext file with inSampleSize downsampling,
    // and Coil's value is a URL + disk cache — neither applies to local decrypted content.
    // DOCUMENT uses the platform android.graphics.pdf.PdfRenderer (see PdfDocument.kt) rather than
    // androidx.pdf:pdf-renderer, which is not published to Google Maven.
    testImplementation(libs.kotlinx.coroutines.test)
}
