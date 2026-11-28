import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    explicitApi()
    jvmToolchain(17)

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        publishLibraryVariants("release")
    }
    // Plain JVM target: lets the whole vision pipeline be tested on desktop against real images.
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.androidx.exifinterface)
        }
    }
}

android {
    namespace = "com.mylo.vision.core"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

val datasetDir: String = (findProperty("nid.dataset.dir") as String?)?.takeIf { it.isNotBlank() }
    ?: System.getenv("NID_DATASET_DIR").orEmpty()
val debugOutDir: String = (findProperty("nid.debug.dir") as String?).orEmpty()

tasks.withType<Test>().configureEach {
    systemProperty("nid.dataset.dir", datasetDir)
    systemProperty("nid.debug.dir", debugOutDir)
    systemProperty("nid.analysis.side", (findProperty("nid.analysis.side") as String?).orEmpty())
    systemProperty("nid.template", (findProperty("nid.template") as String?).orEmpty())
    systemProperty("nid.reference.dir", (findProperty("nid.reference.dir") as String?) ?: System.getenv("NID_REFERENCE_DIR").orEmpty())
    systemProperty("nid.debug.filter", (findProperty("nid.debug.filter") as String?).orEmpty())
    maxHeapSize = "2g"
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
