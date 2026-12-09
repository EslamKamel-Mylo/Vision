import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
}

// A4 contract scanner: page detection, quality, auto-capture, processing and multi-page sessions.
// Reuses the generic CV primitives of :vision-core; does not use any Egyptian-ID specific code.
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    explicitApi()
    jvmToolchain(17)

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        publishLibraryVariants("release")
    }
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":vision-core"))
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

android {
    namespace = "com.mylo.vision.a4"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

tasks.withType<Test>().configureEach {
    // Folder of real A4 photos (never committed). Files with "neg" in the name must be rejected.
    systemProperty("a4.dataset.dir", (findProperty("a4.dataset.dir") as String?) ?: System.getenv("A4_DATASET_DIR").orEmpty())
    findProperty("a4.verbose")?.let { systemProperty("a4.verbose", it) }
    systemProperty("a4.debug.dir", (findProperty("a4.debug.dir") as String?).orEmpty())
    // ContractModelTrainer writes the trained document-type model here (a generated Kotlin source file).
    systemProperty("a4.model.out", (findProperty("a4.model.out") as String?).orEmpty())
    // ContractModelTrainer: labelled photos evaluated with the trained model but never trained on.
    systemProperty("a4.holdout.dir", (findProperty("a4.holdout.dir") as String?).orEmpty())
    maxHeapSize = "2g"
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
