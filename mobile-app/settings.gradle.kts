pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "9.5.3"
        id("com.android.library") version "9.5.3"
        id("org.jetbrains.kotlin.android") version "2.5.0"
        id("org.jetbrains.kotlin.jvm") version "2.5.0"
        id("com.google.devtools.ksp") version "2.3.12"
        id("com.google.dagger.hilt.android") version "2.61"
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        val central = mavenCentral()
        mavenLocal { content { includeGroup("studio.zaha.uniswap") } }
        exclusiveContent {
            forRepositories(central)
            filter { includeModule("io.github.haven-hvn", "foc-cache") }
        }
        maven(url = "https://jitpack.io")
        maven(url = "https://central.sonatype.com/repository/maven-snapshots/")
    }
}

rootProject.name = "haven-mobile"

include(":app")
include(":core-domain")
include(":core-design")
include(":core-wallet")
include(":core-haven-aol")
include(":core-arkiv")
include(":core-collections")
include(":core-crypto")
include(":core-attestation")
include(":core-cache")
include(":core-cache-mirror")
include(":core-security")
include(":core-xmtp")
include(":feature-onboarding")
include(":feature-library")
include(":feature-watch")
include(":feature-community")
include(":feature-launches")
include(":feature-settings")
include(":feature-identity")

includeBuild("build-logic")