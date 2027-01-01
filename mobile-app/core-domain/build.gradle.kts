import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    id("haven.android.library")
    id("jacoco")
}

android {
    namespace = "haven.mobile.core.domain"
}

// Coverage pilot (requirements §6 names this module for an 80% floor): report-only
// for now, produced in CI where the RAM is. Class dirs cover Kotlin + javac output;
// generated R/BuildConfig classes are excluded so the denominator is our code.
tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    // AGP 9.5's class-output layout differs from the classic tmp/javac paths —
    // the first pilot run produced an empty report (exec session, zero classes).
    // Sweep every debug-variant class tree instead; test classes live under
    // debugUnitTest paths, which the **/debug/ segment does not match.
    classDirectories.setFrom(
        fileTree(layout.buildDirectory) {
            include("**/debug/**/*.class")
            exclude(
                "**/R.class", "**/R\$*.class", "**/BuildConfig.class",
                "**/test/**", "**/androidTest/**",
            )
        },
    )
    doFirst {
        val classFiles = classDirectories.files.count { it.extension == "class" }
        println("jacocoTestReport: $classFiles class files in classDirectories")
    }
    sourceDirectories.setFrom(files("src/main/kotlin", "src/main/java"))
    executionData.setFrom(fileTree(layout.buildDirectory.dir("jacoco")) { include("**/*.exec") })
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines)
    api("io.github.haven-hvn:foc-cache:0.17.0")
    // `Instant` appears in MediaItem/Attestation signatures, so consumers must be able to see
    // it. As `implementation` this compiled here but broke any module that touched createdAt.
    api(libs.kotlinx.datetime)
}
